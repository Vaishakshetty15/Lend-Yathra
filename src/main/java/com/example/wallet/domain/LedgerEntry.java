package com.example.wallet.domain;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** One immutable ledger row. No setters, all columns updatable=false: the ledger is append-only. */
@Entity
@Table(name = "transactions")
public class LedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "wallet_id", nullable = false, updatable = false)
    private UUID walletId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private TxType type;

    @Column(nullable = false, updatable = false)
    private BigDecimal amount;

    @Column(name = "balance_after", nullable = false, updatable = false)
    private BigDecimal balanceAfter;

    @Column(name = "transfer_id", updatable = false)
    private UUID transferId;

    @Column(name = "counterparty_wallet_id", updatable = false)
    private UUID counterpartyWalletId;

    @Column(name = "idempotency_key", updatable = false)
    private String idempotencyKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected LedgerEntry() {} // JPA

    public LedgerEntry(UUID walletId, TxType type, BigDecimal amount, BigDecimal balanceAfter,
                       UUID transferId, UUID counterpartyWalletId, String idempotencyKey) {
        this.walletId = walletId;
        this.type = type;
        this.amount = amount;
        this.balanceAfter = balanceAfter;
        this.transferId = transferId;
        this.counterpartyWalletId = counterpartyWalletId;
        this.idempotencyKey = idempotencyKey;
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public UUID getId() { return id; }
    public UUID getWalletId() { return walletId; }
    public TxType getType() { return type; }
    public BigDecimal getAmount() { return amount; }
    public BigDecimal getBalanceAfter() { return balanceAfter; }
    public UUID getTransferId() { return transferId; }
    public UUID getCounterpartyWalletId() { return counterpartyWalletId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public Instant getCreatedAt() { return createdAt; }
}
