package com.example.wallet.ledger;

import java.util.List;
import java.util.UUID;

/**
 * One movement of money. (sourceType, sourceId, purpose) identifies it and can only ever be posted once.
 * Lines on the same wallet are applied in order, so the balance must not dip below zero part-way.
 */
public record JournalRequest(String sourceType, UUID sourceId, String purpose, String description,
                             List<JournalLine> lines) {}
