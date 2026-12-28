package com.example.wallet.ledger;

import java.util.List;
import java.util.UUID;

/** What was written: postings are in the same order as the requested lines. */
public record PostedEntry(UUID entryId, List<Posting> postings) {}
