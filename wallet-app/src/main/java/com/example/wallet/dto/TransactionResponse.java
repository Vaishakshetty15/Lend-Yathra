package com.example.wallet.dto;

import com.example.wallet.domain.Transfer;
import com.example.wallet.domain.TxType;
import com.example.wallet.ledger.Direction;
import com.example.wallet.ledger.WalletMovement;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record TransactionResponse(UUID transactionId, UUID walletId, TxType type, BigDecimal amount,
                                  BigDecimal balanceAfter, UUID transferId, UUID counterpartyWalletId,
                                  Instant createdAt) {
    /** @param transfer the transfer behind this movement, or null if it was not a transfer */
    public static TransactionResponse from(UUID walletId, WalletMovement m, Transfer transfer) {
        boolean in = m.direction() == Direction.CREDIT; // a wallet is a liability: credit means money in
        TxType type = transfer == null ? (in ? TxType.CREDIT : TxType.DEBIT)
                : (in ? TxType.TRANSFER_IN : TxType.TRANSFER_OUT);
        UUID transferId = transfer == null ? null : transfer.getId();
        UUID counterparty = transfer == null ? null : in ? transfer.getFromWalletId() : transfer.getToWalletId();
        return new TransactionResponse(m.postingId(), walletId, type, m.amount(), m.balanceAfter(),
                transferId, counterparty, m.createdAt());
    }
}
