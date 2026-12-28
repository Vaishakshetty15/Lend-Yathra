package com.example.wallet.domain;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/** A wallet-to-wallet transfer and its idempotency key. The money movement itself is in the ledger. */
@Entity
@Table(name = "transfers")
public class Transfer {

    public static final String SOURCE_TYPE = "TRANSFER";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "from_wallet_id", nullable = false, updatable = false)
    private UUID fromWalletId;

    @Column(name = "to_wallet_id", nullable = false, updatable = false)
    private UUID toWalletId;

    @Column(nullable = false, updatable = false)
    private BigDecimal amount;

    @Column(name = "idempotency_key", nullable = false, updatable = false)
    private String idempotencyKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Transfer() {} // JPA

    public Transfer(UUID fromWalletId, UUID toWalletId, BigDecimal amount, String idempotencyKey) {
        this.fromWalletId = fromWalletId;
        this.toWalletId = toWalletId;
        this.amount = amount;
        this.idempotencyKey = idempotencyKey;
        this.createdAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    public UUID getId() { return id; }
    public UUID getFromWalletId() { return fromWalletId; }
    public UUID getToWalletId() { return toWalletId; }
    public BigDecimal getAmount() { return amount; }
    public Instant getCreatedAt() { return createdAt; }
}
