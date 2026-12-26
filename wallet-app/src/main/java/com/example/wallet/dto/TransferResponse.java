package com.example.wallet.dto;

import com.example.wallet.domain.LedgerEntry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransferResponse(UUID transferId, UUID fromWalletId, UUID toWalletId, BigDecimal amount,
                               Instant createdAt) {
    /** Built from the sender's TRANSFER_OUT row, so a replay can rebuild the same response from the ledger. */
    public static TransferResponse from(LedgerEntry out) {
        return new TransferResponse(out.getTransferId(), out.getWalletId(),
                out.getCounterpartyWalletId(), out.getAmount(), out.getCreatedAt());
    }
}
