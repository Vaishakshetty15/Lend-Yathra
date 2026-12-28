package com.example.wallet.ledger;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One debit or credit against one account. Append-only, also enforced by a DB trigger. */
@Entity
@Table(name = "postings")
public class Posting {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "journal_entry_id", nullable = false, updatable = false)
    private UUID journalEntryId;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private Direction direction;

    @Column(nullable = false, updatable = false)
    private BigDecimal amount;

    /** Wallet accounts only; null for system accounts. */
    @Column(name = "balance_after", updatable = false)
    private BigDecimal balanceAfter;

    // Set by the app after the wallet lock is held. The column default is the transaction START time,
    // which can disagree with the order in which balance_after was computed.
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Posting() {} // JPA

    Posting(UUID journalEntryId, UUID accountId, Direction direction, BigDecimal amount,
            BigDecimal balanceAfter, Instant createdAt) {
        this.journalEntryId = journalEntryId;
        this.accountId = accountId;
        this.direction = direction;
        this.amount = amount;
        this.balanceAfter = balanceAfter;
        this.createdAt = createdAt;
    }

    public UUID getId() { return id; }
    public UUID getAccountId() { return accountId; }
    public Direction getDirection() { return direction; }
    public BigDecimal getAmount() { return amount; }
    public BigDecimal getBalanceAfter() { return balanceAfter; }
    public Instant getCreatedAt() { return createdAt; }
}
