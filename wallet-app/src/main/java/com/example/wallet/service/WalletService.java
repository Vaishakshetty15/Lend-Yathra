package com.example.wallet.service;

import com.example.wallet.dto.*;
import com.example.wallet.exception.WalletAlreadyExistsException;
import com.example.wallet.ledger.Direction;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * NOT transactional on purpose. A unique violation surfaces at commit, after Postgres has aborted the
 * transaction, so it can only be handled OUTSIDE the @Transactional proxy, by re-reading in a fresh tx.
 *
 * In practice same-key requests serialize on the wallet row lock and the second one finds the row in
 * WalletOperations' lookup; this catch is defence in depth for any path that bypasses the lock.
 */
@Service
public class WalletService {

    private static final Logger log = LoggerFactory.getLogger(WalletService.class);
    static final String TRANSFER_CONSTRAINT = "uq_transfer_idem";
    static final String ADJUSTMENT_CONSTRAINT = "uq_adjustment_idem";
    static final String WALLET_USER_CONSTRAINT = "uq_wallet_user";

    private final WalletOperations ops;

    public WalletService(WalletOperations ops) { this.ops = ops; }

    public WalletResponse createWallet(UUID userId) {
        try {
            return ops.createWallet(userId);
        } catch (DataIntegrityViolationException e) {
            if (isViolationOf(e, WALLET_USER_CONSTRAINT)) throw new WalletAlreadyExistsException(userId);
            throw e;
        }
    }

    public AdjustmentResponse adjust(UUID walletId, Direction direction, BigDecimal amount, String reason, String key) {
        return withReplay(ADJUSTMENT_CONSTRAINT,
                () -> ops.adjust(walletId, direction, amount, reason, key),
                () -> ops.findAdjustmentReplay(walletId, direction, amount, reason, key));
    }

    public TransferResponse transfer(UUID from, UUID to, BigDecimal amount, String key) {
        return withReplay(TRANSFER_CONSTRAINT,
                () -> ops.transfer(from, to, amount, key),
                () -> ops.findTransferReplay(from, key, to, amount));
    }

    public BalanceResponse getBalance(UUID walletId) { return ops.getBalance(walletId); }

    public PageResponse<TransactionResponse> getTransactions(UUID walletId, int page, int size) {
        return ops.getTransactions(walletId, page, size);
    }

    private static <T> T withReplay(String idempotencyConstraint, Supplier<T> operation,
                                    Supplier<Optional<T>> storedResult) {
        try {
            return operation.get();
        } catch (DataIntegrityViolationException e) {
            if (!isViolationOf(e, idempotencyConstraint)) throw e; // e.g. CHECK/FK violation: a real error
            log.info("idempotency race resolved via unique constraint; returning stored result");
            return storedResult.get().orElseThrow(() -> e);
        }
    }

    /** True only for the named constraint, so a CHECK or FK violation is never mistaken for a replay. */
    static boolean isViolationOf(Throwable e, String constraint) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof org.hibernate.exception.ConstraintViolationException c
                    && constraint.equalsIgnoreCase(c.getConstraintName())) {
                return true;
            }
            // Fallback: Postgres message is: ... violates unique constraint "uq_transfer_idem"
            if (t.getMessage() != null && t.getMessage().contains("\"" + constraint + "\"")) {
                return true;
            }
        }
        return false;
    }
}
