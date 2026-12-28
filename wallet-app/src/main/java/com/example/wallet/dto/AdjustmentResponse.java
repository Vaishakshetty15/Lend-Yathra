package com.example.wallet.dto;

import com.example.wallet.domain.Adjustment;
import com.example.wallet.ledger.Direction;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record AdjustmentResponse(UUID adjustmentId, UUID walletId, Direction direction, BigDecimal amount,
                                 BigDecimal balanceAfter, String reason, Instant createdAt) {
    public static AdjustmentResponse from(Adjustment a, BigDecimal balanceAfter) {
        return new AdjustmentResponse(a.getId(), a.getWalletId(), a.getDirection(), a.getAmount(),
                balanceAfter, a.getReason(), a.getCreatedAt());
    }
}
