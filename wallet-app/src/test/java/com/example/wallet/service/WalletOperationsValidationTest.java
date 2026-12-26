package com.example.wallet.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.example.wallet.domain.LedgerEntry;
import com.example.wallet.domain.TxType;
import com.example.wallet.domain.Wallet;
import com.example.wallet.dto.TransactionResponse;
import com.example.wallet.exception.*;
import com.example.wallet.repository.LedgerRepository;
import com.example.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

/** Pure unit tests (Mockito, no Spring, no DB): the service's validation and decision rules. */
@ExtendWith(MockitoExtension.class)
class WalletOperationsValidationTest {

    @Mock WalletRepository wallets;
    @Mock LedgerRepository ledger;
    WalletOperations ops;

    final UUID walletId = UUID.randomUUID();

    @BeforeEach
    void setUp() { ops = new WalletOperations(wallets, ledger); }

    @ParameterizedTest(name = "amount {0} is rejected")
    @ValueSource(strings = {"0", "0.00", "-1", "-0.01", "1.234", "0.001", "1.230"})
    @DisplayName("normalizeAmount rejects zero, negative and >2 decimal places (even 1.230)")
    void rejectsBadAmounts(String amount) {
        assertThrows(InvalidRequestException.class, () -> WalletOperations.normalizeAmount(new BigDecimal(amount)));
    }

    @Test @DisplayName("normalizeAmount rejects null")
    void rejectsNull() {
        assertThrows(InvalidRequestException.class, () -> WalletOperations.normalizeAmount(null));
    }

    @ParameterizedTest(name = "{0} normalizes to {1}")
    @ValueSource(strings = {"5|5.00", "100.5|100.50", "0.01|0.01", "7.00|7.00"})
    @DisplayName("normalizeAmount fixes scale to 2 ")
    void normalizes(String pair) {
        String[] p = pair.split("\\|");
        assertEquals(new BigDecimal(p[1]), WalletOperations.normalizeAmount(new BigDecimal(p[0])));
    }

    @Test @DisplayName("credit with an invalid amount never touches the database")
    void invalidAmountNoDbAccess() {
        assertThrows(InvalidRequestException.class, () -> ops.credit(walletId, new BigDecimal("0"), "k"));
        verifyNoInteractions(wallets, ledger);
    }

    @Test @DisplayName("transfer to the same wallet is rejected before any lock is taken")
    void selfTransfer() {
        assertThrows(InvalidRequestException.class, () -> ops.transfer(walletId, walletId, BigDecimal.TEN, "k"));
        verifyNoInteractions(wallets, ledger);
    }

    @Test @DisplayName("credit to an unknown wallet -> 404 and no ledger write")
    void unknownWallet() {
        when(wallets.findByIdForUpdate(walletId)).thenReturn(Optional.empty());
        assertThrows(WalletNotFoundException.class, () -> ops.credit(walletId, BigDecimal.TEN, "k"));
        verifyNoInteractions(ledger);
    }

    @Test @DisplayName("transfer where the lock query finds only one wallet -> 404 and no ledger write")
    void transferMissingCounterparty() {
        UUID other = UUID.randomUUID();
        Wallet only = mock(Wallet.class);
        when(only.getId()).thenReturn(walletId);
        when(wallets.findAllByIdInForUpdate(any())).thenReturn(List.of(only));
        assertThrows(WalletNotFoundException.class, () -> ops.transfer(walletId, other, BigDecimal.TEN, "k"));
        verifyNoInteractions(ledger);
    }

    @Test @DisplayName("replay with the same key and amount returns the stored result, writes nothing")
    void replayReturnsStored() {
        stubLockedWallet();
        LedgerEntry stored = new LedgerEntry(walletId, TxType.CREDIT, new BigDecimal("100.50"), new BigDecimal("100.50"), null, null, "k");
        when(ledger.findByWalletIdAndIdempotencyKey(walletId, "k")).thenReturn(Optional.of(stored));

        TransactionResponse r = ops.credit(walletId, new BigDecimal("100.5"), "k"); // 100.5 == 100.50
        assertEquals(new BigDecimal("100.50"), r.amount());
        verify(ledger, never()).save(any());
    }

    @Test @DisplayName("same key with a different amount -> idempotency conflict, writes nothing")
    void replayDifferentAmount() {
        stubLockedWallet();
        when(ledger.findByWalletIdAndIdempotencyKey(walletId, "k")).thenReturn(Optional.of(
                new LedgerEntry(walletId, TxType.CREDIT, new BigDecimal("100.50"), new BigDecimal("100.50"), null, null, "k")));
        assertThrows(IdempotencyConflictException.class, () -> ops.credit(walletId, new BigDecimal("5"), "k"));
        verify(ledger, never()).save(any());
    }

    @Test @DisplayName("same key used for a different operation type -> idempotency conflict")
    void replayDifferentType() {
        stubLockedWallet();
        when(ledger.findByWalletIdAndIdempotencyKey(walletId, "k")).thenReturn(Optional.of(
                new LedgerEntry(walletId, TxType.CREDIT, new BigDecimal("10.00"), new BigDecimal("10.00"), null, null, "k")));
        assertThrows(IdempotencyConflictException.class, () -> ops.debit(walletId, BigDecimal.TEN, "k"));
    }

    @Test @DisplayName("only the idempotency constraint counts as a replay; CHECK/FK violations do not")
    void constraintMatching() {
        var idem = new DataIntegrityViolationException("x", new RuntimeException(
                "ERROR: duplicate key value violates unique constraint \"uq_wallet_idem\""));
        var check = new DataIntegrityViolationException("x", new RuntimeException(
                "ERROR: new row violates check constraint \"ck_balance_non_negative\""));
        assertTrue(WalletService.isViolationOf(idem, WalletService.IDEMPOTENCY_CONSTRAINT));
        assertFalse(WalletService.isViolationOf(check, WalletService.IDEMPOTENCY_CONSTRAINT));
    }

    private void stubLockedWallet() {
        when(wallets.findByIdForUpdate(walletId)).thenReturn(Optional.of(new Wallet(UUID.randomUUID())));
    }
}
