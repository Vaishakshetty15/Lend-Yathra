package com.example.wallet.ledger;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** One posting on a wallet, with the business operation that caused it. */
public record WalletMovement(UUID postingId, String sourceType, UUID sourceId, Direction direction,
                             BigDecimal amount, BigDecimal balanceAfter, Instant createdAt) {}
