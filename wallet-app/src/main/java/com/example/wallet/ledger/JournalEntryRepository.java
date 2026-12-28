package com.example.wallet.ledger;

import java.util.UUID;
import org.springframework.data.repository.Repository;

interface JournalEntryRepository extends Repository<JournalEntry, UUID> {

    JournalEntry save(JournalEntry entry);
}
