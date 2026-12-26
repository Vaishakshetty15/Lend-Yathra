package com.example.wallet.exception;

import java.util.UUID;

public class InsufficientBalanceException extends RuntimeException {
    public InsufficientBalanceException(UUID walletId) { super("Insufficient balance in wallet: " + walletId); }
}
