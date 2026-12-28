package com.example.wallet.ledger;

import jakarta.persistence.*;
import java.util.UUID;

/** Header of one balanced movement. Append-only, also enforced by a DB trigger. */
@Entity
@Table(name = "journal_entries")
public class JournalEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "source_type", nullable = false, updatable = false)
    private String sourceType;

    @Column(name = "source_id", nullable = false, updatable = false)
    private UUID sourceId;

    @Column(nullable = false, updatable = false)
    private String purpose;

    @Column(updatable = false)
    private String description;

    protected JournalEntry() {} // JPA

    JournalEntry(String sourceType, UUID sourceId, String purpose, String description) {
        this.sourceType = sourceType;
        this.sourceId = sourceId;
        this.purpose = purpose;
        this.description = description;
    }

    public UUID getId() { return id; }
}
