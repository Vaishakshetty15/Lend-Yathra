package com.example.wallet.service;

import com.example.wallet.domain.Adjustment;
import com.example.wallet.domain.Transfer;
import com.example.wallet.domain.Wallet;
import com.example.wallet.dto.*;
import com.example.wallet.exception.*;
import com.example.wallet.ledger.AccountRef;
import com.example.wallet.ledger.Direction;
import com.example.wallet.ledger.JournalLine;
import com.example.wallet.ledger.JournalRequest;
import com.example.wallet.ledger.PostedEntry;
import com.example.wallet.ledger.PostingService;
import com.example.wallet.ledger.SystemAccount;
import com.example.wallet.ledger.WalletMovement;
import com.example.wallet.repository.AdjustmentRepository;
import com.example.wallet.repository.TransferRepository;
import com.example.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transactional core. Each public write method is ONE short DB transaction:
 *   lock wallet(s) -> idempotency lookup -> record the operation -> post to the ledger -> commit.
 * Isolation: default READ COMMITTED. Sufficient because the row locks serialize writers, and each
 * statement takes a fresh snapshot, so the lookup after the lock sees what the previous lock holder committed.
 * Called only via WalletService so the Spring proxy applies (self-calls would bypass @Transactional).
 */
@Service
public class WalletOperations {

    private static final Logger log = LoggerFactory.getLogger(WalletOperations.class);

    private static final String PURPOSE = "MAIN"; // each operation so far moves money once

    private final WalletRepository wallets;
    private final TransferRepository transfers;
    private final AdjustmentRepository adjustments;
    private final PostingService ledger;

    public WalletOperations(WalletRepository wallets, TransferRepository transfers, AdjustmentRepository adjustments,
                            PostingService ledger) {
        this.wallets = wallets;
        this.transfers = transfers;
        this.adjustments = adjustments;
        this.ledger = ledger;
    }

    @Transactional
    public WalletResponse createWallet(UUID userId) {
        // Fast path for the common duplicate; the concurrent race is caught via uq_wallet_user in WalletService.
        if (wallets.existsByUserId(userId)) {
            throw new WalletAlreadyExistsException(userId);
        }
        Wallet w = wallets.save(new Wallet(userId));
        logAfterCommit("wallet created walletId={} userId={}", w.getId(), userId);
        return WalletResponse.from(w);
    }

    /** Admin correction, the only way money enters or leaves a wallet until deposits and withdrawals exist. */
    @Transactional
    public AdjustmentResponse adjust(UUID walletId, Direction direction, BigDecimal rawAmount, String reason,
                                     String key) {
        BigDecimal amount = normalizeAmount(rawAmount);
        // Lock before the replay check, so a concurrent request with the same key has committed by then.
        // Must also be the FIRST read of this wallet in the tx, or Hibernate may hand back a stale cached copy.
        wallets.findByIdForUpdate(walletId).orElseThrow(() -> new WalletNotFoundException(walletId));

        // Replay check BEFORE the balance check: a retried debit must return its original 200, not a new 422.
        Optional<Adjustment> prior = adjustments.findByWalletIdAndIdempotencyKey(walletId, key);
        if (prior.isPresent()) {
            log.info("idempotent replay ADJUSTMENT walletId={} key={}", walletId, key);
            return storedAdjustment(prior.get(), direction, amount, reason, key);
        }

        Adjustment adjustment = adjustments.save(new Adjustment(walletId, direction, amount, reason, key));
        PostedEntry entry = ledger.post(new JournalRequest(Adjustment.SOURCE_TYPE, adjustment.getId(), PURPOSE, reason,
                List.of(new JournalLine(AccountRef.wallet(walletId), direction, amount),
                        new JournalLine(AccountRef.system(SystemAccount.ADJUSTMENTS), direction.opposite(), amount))));
        BigDecimal balanceAfter = entry.postings().get(0).getBalanceAfter(); // the wallet line
        logAfterCommit("ADJUSTMENT {} walletId={} adjustmentId={} amount={} balanceAfter={}",
                direction, walletId, adjustment.getId(), amount, balanceAfter);
        return AdjustmentResponse.from(adjustment, balanceAfter);
    }

    @Transactional
    public TransferResponse transfer(UUID fromId, UUID toId, BigDecimal rawAmount, String key) {
        BigDecimal amount = normalizeAmount(rawAmount);
        if (fromId.equals(toId)) { // also guards the lock query: IN (a,a) would return 1 row and look like a 404
            throw new InvalidRequestException("Cannot transfer to the same wallet");
        }
        List<Wallet> locked = wallets.findAllByIdInForUpdate(List.of(fromId, toId));
        requirePresent(locked, fromId);
        requirePresent(locked, toId);

        // Key is scoped to the source wallet, which we hold locked.
        Optional<Transfer> prior = transfers.findByFromWalletIdAndIdempotencyKey(fromId, key);
        if (prior.isPresent()) {
            log.info("idempotent replay TRANSFER from={} key={}", fromId, key);
            return TransferResponse.from(requireSameTransfer(prior.get(), toId, amount, key));
        }

        Transfer transfer = transfers.save(new Transfer(fromId, toId, amount, key));
        // An overdraft throws here and rolls the transfer row back with everything else.
        ledger.post(new JournalRequest(Transfer.SOURCE_TYPE, transfer.getId(), PURPOSE, null,
                List.of(JournalLine.debit(AccountRef.wallet(fromId), amount),
                        JournalLine.credit(AccountRef.wallet(toId), amount))));
        logAfterCommit("TRANSFER transferId={} from={} to={} amount={}", transfer.getId(), fromId, toId, amount);
        return TransferResponse.from(transfer);
    }

    /** Used by WalletService after a unique-key race: fresh tx, because the failed one is aborted. */
    @Transactional(readOnly = true)
    public Optional<AdjustmentResponse> findAdjustmentReplay(UUID walletId, Direction direction, BigDecimal amount,
                                                             String reason, String key) {
        return adjustments.findByWalletIdAndIdempotencyKey(walletId, key)
                .map(a -> storedAdjustment(a, direction, amount, reason, key));
    }

    @Transactional(readOnly = true)
    public Optional<TransferResponse> findTransferReplay(UUID fromId, String key, UUID toId, BigDecimal amount) {
        return transfers.findByFromWalletIdAndIdempotencyKey(fromId, key)
                .map(t -> TransferResponse.from(requireSameTransfer(t, toId, amount, key)));
    }

    @Transactional(readOnly = true)
    public BalanceResponse getBalance(UUID walletId) {
        // No lock: a plain read returns the latest committed balance under READ COMMITTED.
        Wallet w = wallets.findById(walletId).orElseThrow(() -> new WalletNotFoundException(walletId));
        return new BalanceResponse(walletId, w.getBalance());
    }

    @Transactional(readOnly = true)
    public PageResponse<TransactionResponse> getTransactions(UUID walletId, int page, int size) {
        if (!wallets.existsById(walletId)) {
            throw new WalletNotFoundException(walletId);
        }
        // NOTE: offset paging + COUNT(*) per request; keyset pagination would scale better and avoid drift.
        Page<WalletMovement> movements = ledger.history(walletId, PageRequest.of(page, size));
        List<UUID> transferIds = movements.stream()
                .filter(m -> m.sourceType().equals(Transfer.SOURCE_TYPE))
                .map(WalletMovement::sourceId)
                .toList();
        Map<UUID, Transfer> byId = transfers.findByIdIn(transferIds).stream()
                .collect(Collectors.toMap(Transfer::getId, Function.identity()));
        return PageResponse.from(movements.map(m -> TransactionResponse.from(walletId, m, byId.get(m.sourceId()))));
    }

    // ---- helpers ----

    private static void requirePresent(List<Wallet> locked, UUID id) {
        if (locked.stream().noneMatch(w -> w.getId().equals(id))) {
            throw new WalletNotFoundException(id);
        }
    }

    /** Same key must mean the same request; otherwise 409 instead of silently returning a different result. */
    private AdjustmentResponse storedAdjustment(Adjustment a, Direction direction, BigDecimal amount, String reason,
                                                String key) {
        if (a.getDirection() != direction || a.getAmount().compareTo(amount) != 0 // compareTo: 100.5 == 100.50
                || !a.getReason().equals(reason)) {
            throw new IdempotencyConflictException(key);
        }
        BigDecimal balanceAfter = ledger.movement(a.getWalletId(), Adjustment.SOURCE_TYPE, a.getId())
                .orElseThrow(() -> new IllegalStateException("Adjustment without a journal entry: " + a.getId()))
                .balanceAfter();
        return AdjustmentResponse.from(a, balanceAfter);
    }

    private static Transfer requireSameTransfer(Transfer t, UUID toId, BigDecimal amount, String key) {
        if (!t.getToWalletId().equals(toId) || t.getAmount().compareTo(amount) != 0) {
            throw new IdempotencyConflictException(key);
        }
        return t;
    }

    /**
     * Defence in depth for non-HTTP callers; same rule as the HTTP @Digits check: strictly more than 2
     * decimal places is rejected (even 1.230), then scale is fixed to 2 to match NUMERIC(19,2).
     */
    static BigDecimal normalizeAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new InvalidRequestException("Amount must be greater than zero");
        }
        if (amount.scale() > 2) {
            throw new InvalidRequestException("Amount must have at most 2 decimal places");
        }
        return amount.setScale(2);
    }

    /** Log money movements only once the commit succeeded, so logs never claim a rolled-back movement. */
    private static void logAfterCommit(String format, Object... args) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { log.info(format, args); }
        });
    }
}
