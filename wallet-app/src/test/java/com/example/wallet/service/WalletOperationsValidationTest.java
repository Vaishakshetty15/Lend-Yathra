package com.example.wallet.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.example.wallet.domain.Adjustment;
import com.example.wallet.domain.Transfer;
import com.example.wallet.domain.Wallet;
import com.example.wallet.dto.AdjustmentResponse;
import com.example.wallet.exception.*;
import com.example.wallet.ledger.Direction;
import com.example.wallet.ledger.PostingService;
import com.example.wallet.ledger.WalletMovement;
import com.example.wallet.repository.AdjustmentRepository;
import com.example.wallet.repository.TransferRepository;
import com.example.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Instant;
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
    @Mock TransferRepository transfers;
    @Mock AdjustmentRepository adjustments;
    @Mock PostingService ledger;
    WalletOperations ops;

    final UUID walletId = UUID.randomUUID();

    @BeforeEach
    void setUp() { ops = new WalletOperations(wallets, transfers, adjustments, ledger); }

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

    @Test @DisplayName("adjustment with an invalid amount never touches the database")
    void invalidAmountNoDbAccess() {
        assertThrows(InvalidRequestException.class,
                () -> ops.adjust(walletId, Direction.CREDIT, new BigDecimal("0"), "r", "k"));
        verifyNoInteractions(wallets, adjustments, ledger);
    }

    @Test @DisplayName("transfer to the same wallet is rejected before any lock is taken")
    void selfTransfer() {
        assertThrows(InvalidRequestException.class, () -> ops.transfer(walletId, walletId, BigDecimal.TEN, "k"));
        verifyNoInteractions(wallets, transfers, ledger);
    }

    @Test @DisplayName("adjusting an unknown wallet -> 404 and nothing written")
    void unknownWallet() {
        when(wallets.findByIdForUpdate(walletId)).thenReturn(Optional.empty());
        assertThrows(WalletNotFoundException.class,
                () -> ops.adjust(walletId, Direction.CREDIT, BigDecimal.TEN, "r", "k"));
        verifyNoInteractions(adjustments, ledger);
    }

    @Test @DisplayName("transfer where the lock query finds only one wallet -> 404 and nothing written")
    void transferMissingCounterparty() {
        UUID other = UUID.randomUUID();
        Wallet only = mock(Wallet.class);
        when(only.getId()).thenReturn(walletId);
        when(wallets.findAllByIdInForUpdate(any())).thenReturn(List.of(only));
        assertThrows(WalletNotFoundException.class, () -> ops.transfer(walletId, other, BigDecimal.TEN, "k"));
        verifyNoInteractions(transfers, ledger);
    }

    @Test @DisplayName("replay with the same key and request returns the stored result, writes nothing")
    void replayReturnsStored() {
        stubStored(Direction.CREDIT, "100.50");
        when(ledger.movement(any(), any(), any())).thenReturn(Optional.of(new WalletMovement(UUID.randomUUID(),
                Adjustment.SOURCE_TYPE, UUID.randomUUID(), Direction.CREDIT, new BigDecimal("100.50"),
                new BigDecimal("100.50"), Instant.now())));

        AdjustmentResponse r = ops.adjust(walletId, Direction.CREDIT, new BigDecimal("100.5"), "r", "k"); // 100.5 == 100.50
        assertEquals(new BigDecimal("100.50"), r.amount());
        assertEquals(new BigDecimal("100.50"), r.balanceAfter());
        verify(adjustments, never()).save(any());
        verify(ledger, never()).post(any());
    }

    @Test @DisplayName("same key with a different amount -> idempotency conflict, writes nothing")
    void replayDifferentAmount() {
        stubStored(Direction.CREDIT, "100.50");
        assertThrows(IdempotencyConflictException.class,
                () -> ops.adjust(walletId, Direction.CREDIT, new BigDecimal("5"), "r", "k"));
        verifyNoInteractions(ledger);
    }

    @Test @DisplayName("same key used for the other direction -> idempotency conflict")
    void replayDifferentDirection() {
        stubStored(Direction.CREDIT, "10.00");
        assertThrows(IdempotencyConflictException.class,
                () -> ops.adjust(walletId, Direction.DEBIT, BigDecimal.TEN, "r", "k"));
    }

    @Test @DisplayName("same key with a different reason -> idempotency conflict")
    void replayDifferentReason() {
        stubStored(Direction.CREDIT, "10.00");
        assertThrows(IdempotencyConflictException.class,
                () -> ops.adjust(walletId, Direction.CREDIT, BigDecimal.TEN, "other", "k"));
    }

    @Test @DisplayName("transfer key reused for a different target -> idempotency conflict, writes nothing")
    void transferReplayDifferentTarget() {
        UUID to = UUID.randomUUID();
        Wallet from = mock(Wallet.class);
        Wallet other = mock(Wallet.class);
        when(from.getId()).thenReturn(walletId);
        when(other.getId()).thenReturn(to);
        when(wallets.findAllByIdInForUpdate(any())).thenReturn(List.of(from, other));
        when(transfers.findByFromWalletIdAndIdempotencyKey(walletId, "k"))
                .thenReturn(Optional.of(new Transfer(walletId, UUID.randomUUID(), new BigDecimal("10.00"), "k")));

        assertThrows(IdempotencyConflictException.class, () -> ops.transfer(walletId, to, BigDecimal.TEN, "k"));
        verifyNoInteractions(ledger);
    }

    @Test @DisplayName("only the idempotency constraint counts as a replay; CHECK/FK violations do not")
    void constraintMatching() {
        var idem = new DataIntegrityViolationException("x", new RuntimeException(
                "ERROR: duplicate key value violates unique constraint \"uq_transfer_idem\""));
        var check = new DataIntegrityViolationException("x", new RuntimeException(
                "ERROR: new row violates check constraint \"ck_balance_non_negative\""));
        assertTrue(WalletService.isViolationOf(idem, WalletService.TRANSFER_CONSTRAINT));
        assertFalse(WalletService.isViolationOf(check, WalletService.TRANSFER_CONSTRAINT));
    }

    private void stubStored(Direction direction, String amount) {
        when(wallets.findByIdForUpdate(walletId)).thenReturn(Optional.of(new Wallet(UUID.randomUUID())));
        when(adjustments.findByWalletIdAndIdempotencyKey(walletId, "k"))
                .thenReturn(Optional.of(new Adjustment(walletId, direction, new BigDecimal(amount), "r", "k")));
    }
}
