package com.example.wallet.service;

import com.example.wallet.domain.LedgerEntry;
import com.example.wallet.domain.TxType;
import com.example.wallet.domain.Wallet;
import com.example.wallet.dto.*;
import com.example.wallet.exception.*;
import com.example.wallet.repository.LedgerRepository;
import com.example.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Transactional core. Each public write method is ONE short DB transaction:
 *   lock wallet(s) -> idempotency lookup -> validate balance -> update balance + insert ledger -> commit.
 * Isolation: default READ COMMITTED. Sufficient because the row locks serialize writers, and each
 * statement takes a fresh snapshot, so the lookup after the lock sees what the previous lock holder committed.
 * Called only via WalletService so the Spring proxy applies (self-calls would bypass @Transactional).
 */
@Service
public class WalletOperations {

    private static final Logger log = LoggerFactory.getLogger(WalletOperations.class);

    private final WalletRepository wallets;
    private final LedgerRepository ledger;

    public WalletOperations(WalletRepository wallets, LedgerRepository ledger) {
        this.wallets = wallets;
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

    @Transactional
    public TransactionResponse credit(UUID walletId, BigDecimal amount, String key) {
        return applySingle(walletId, amount, key, TxType.CREDIT);
    }

    @Transactional
    public TransactionResponse debit(UUID walletId, BigDecimal amount, String key) {
        return applySingle(walletId, amount, key, TxType.DEBIT);
    }

    private TransactionResponse applySingle(UUID walletId, BigDecimal rawAmount, String key, TxType type) {
        BigDecimal amount = normalizeAmount(rawAmount);
        // Must be the FIRST read of this wallet in the tx; otherwise Hibernate may hand back a stale cached copy.
        Wallet w = wallets.findByIdForUpdate(walletId).orElseThrow(() -> new WalletNotFoundException(walletId));

        // Replay check BEFORE the balance check: a retried debit must return its original 200, not a new 422.
        Optional<LedgerEntry> prior = ledger.findByWalletIdAndIdempotencyKey(walletId, key);
        if (prior.isPresent()) {
            log.info("idempotent replay {} walletId={} key={}", type, walletId, key);
            return TransactionResponse.from(requireSameSingle(prior.get(), type, amount, key));
        }

        if (type == TxType.CREDIT) w.credit(amount); else w.debit(amount);
        // Wallet UPDATE is flushed by dirty checking at commit, in the same transaction as this INSERT.
        LedgerEntry e = ledger.save(new LedgerEntry(walletId, type, amount, w.getBalance(), null, null, key));
        logAfterCommit("{} walletId={} txId={} amount={} balanceAfter={}", type, walletId, e.getId(), amount, w.getBalance());
        return TransactionResponse.from(e);
    }

    @Transactional
    public TransferResponse transfer(UUID fromId, UUID toId, BigDecimal rawAmount, String key) {
        BigDecimal amount = normalizeAmount(rawAmount);
        if (fromId.equals(toId)) { // also guards the lock query: IN (a,a) would return 1 row and look like a 404
            throw new InvalidRequestException("Cannot transfer to the same wallet");
        }
        List<Wallet> locked = wallets.findAllByIdInForUpdate(List.of(fromId, toId));
        Wallet from = pick(locked, fromId);
        Wallet to = pick(locked, toId);

        // Key is scoped to the source wallet (stored on the TRANSFER_OUT row), which we hold locked.
        Optional<LedgerEntry> prior = ledger.findByWalletIdAndIdempotencyKey(fromId, key);
        if (prior.isPresent()) {
            log.info("idempotent replay TRANSFER from={} key={}", fromId, key);
            return TransferResponse.from(requireSameTransfer(prior.get(), toId, amount, key));
        }

        from.debit(amount); // throws 422 before anything is written
        to.credit(amount);
        UUID transferId = UUID.randomUUID();
        LedgerEntry out = ledger.save(new LedgerEntry(fromId, TxType.TRANSFER_OUT, amount, from.getBalance(), transferId, toId, key));
        ledger.save(new LedgerEntry(toId, TxType.TRANSFER_IN, amount, to.getBalance(), transferId, fromId, null));
        logAfterCommit("TRANSFER transferId={} from={} to={} amount={}", transferId, fromId, toId, amount);
        return TransferResponse.from(out);
    }

    /** Used by WalletService after a unique-key race: fresh tx, because the failed one is aborted. */
    @Transactional(readOnly = true)
    public Optional<TransactionResponse> findSingleReplay(UUID walletId, String key, TxType type, BigDecimal amount) {
        return ledger.findByWalletIdAndIdempotencyKey(walletId, key)
                .map(e -> TransactionResponse.from(requireSameSingle(e, type, amount, key)));
    }

    @Transactional(readOnly = true)
    public Optional<TransferResponse> findTransferReplay(UUID fromId, String key, UUID toId, BigDecimal amount) {
        return ledger.findByWalletIdAndIdempotencyKey(fromId, key)
                .map(e -> TransferResponse.from(requireSameTransfer(e, toId, amount, key)));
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
        // id tiebreaker keeps page order stable when createdAt ties; matches idx_tx_wallet_history
        var pageable = PageRequest.of(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        // NOTE: offset paging + COUNT(*) per request; keyset pagination would scale better and avoid drift.
        return PageResponse.from(ledger.findByWalletId(walletId, pageable).map(TransactionResponse::from));
    }

    // ---- helpers ----

    private static Wallet pick(List<Wallet> locked, UUID id) {
        return locked.stream().filter(w -> w.getId().equals(id)).findFirst()
                .orElseThrow(() -> new WalletNotFoundException(id));
    }

    /** Same key must mean the same request; otherwise 409 instead of silently returning a different result. */
    private static LedgerEntry requireSameSingle(LedgerEntry e, TxType type, BigDecimal amount, String key) {
        if (e.getType() != type || e.getAmount().compareTo(amount) != 0) { // compareTo: 100.5 == 100.50
            throw new IdempotencyConflictException(key);
        }
        return e;
    }

    private static LedgerEntry requireSameTransfer(LedgerEntry e, UUID toId, BigDecimal amount, String key) {
        if (e.getType() != TxType.TRANSFER_OUT || !toId.equals(e.getCounterpartyWalletId())
                || e.getAmount().compareTo(amount) != 0) {
            throw new IdempotencyConflictException(key);
        }
        return e;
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
