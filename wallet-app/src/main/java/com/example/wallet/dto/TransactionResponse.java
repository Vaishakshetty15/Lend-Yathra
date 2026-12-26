package com.example.wallet.dto;

import com.example.wallet.domain.LedgerEntry;
import com.example.wallet.domain.TxType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransactionResponse(UUID transactionId, UUID walletId, TxType type, BigDecimal amount,
                                  BigDecimal balanceAfter, UUID transferId, UUID counterpartyWalletId,
                                  Instant createdAt) {
    public static TransactionResponse from(LedgerEntry e) {
        return new TransactionResponse(e.getId(), e.getWalletId(), e.getType(), e.getAmount(),
                e.getBalanceAfter(), e.getTransferId(), e.getCounterpartyWalletId(), e.getCreatedAt());
    }
}
