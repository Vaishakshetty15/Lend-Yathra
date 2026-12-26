package com.example.wallet.dto;

import com.example.wallet.domain.Wallet;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record WalletResponse(UUID walletId, UUID userId, BigDecimal balance, Instant createdAt) {
    public static WalletResponse from(Wallet w) {
        return new WalletResponse(w.getId(), w.getUserId(), w.getBalance(), w.getCreatedAt());
    }
}
