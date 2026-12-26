package com.example.wallet.domain;

import static org.junit.jupiter.api.Assertions.*;

import com.example.wallet.exception.InsufficientBalanceException;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class WalletTest {

    private static BigDecimal bd(String s) { return new BigDecimal(s); }

    @Test @DisplayName("new wallet starts at 0.00")
    void startsAtZero() {
        assertEquals(bd("0.00"), new Wallet(UUID.randomUUID()).getBalance());
    }

    @Test @DisplayName("credit adds, debit subtracts")
    void creditAndDebit() {
        Wallet w = new Wallet(UUID.randomUUID());
        w.credit(bd("100.50"));
        w.debit(bd("40.00"));
        assertEquals(bd("60.50"), w.getBalance());
    }

    @Test @DisplayName("debit of the exact balance is allowed and leaves 0.00")
    void debitExactBalance() {
        Wallet w = new Wallet(UUID.randomUUID());
        w.credit(bd("10.00"));
        w.debit(bd("10.00"));
        assertEquals(0, w.getBalance().signum());
    }

    @Test @DisplayName("debit above the balance throws and leaves the balance unchanged")
    void overdraftRejected() {
        Wallet w = new Wallet(UUID.randomUUID());
        w.credit(bd("10.00"));
        assertThrows(InsufficientBalanceException.class, () -> w.debit(bd("10.01")));
        assertEquals(bd("10.00"), w.getBalance());
    }
}
