package com.example.wallet.dto;

import com.example.wallet.domain.Transfer;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransferResponse(UUID transferId, UUID fromWalletId, UUID toWalletId, BigDecimal amount,
                               Instant createdAt) {
    public static TransferResponse from(Transfer t) {
        return new TransferResponse(t.getId(), t.getFromWalletId(), t.getToWalletId(), t.getAmount(), t.getCreatedAt());
    }
}
