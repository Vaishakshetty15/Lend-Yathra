package com.example.wallet.ledger;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** What the books said at one instant. */
public record ReconciliationReport(BigDecimal totalDebits, BigDecimal totalCredits, List<WalletDrift> drifted) {

    /** A wallet whose cached balance is not what its postings add up to. */
    public record WalletDrift(UUID walletId, BigDecimal cachedBalance, BigDecimal postedBalance) {}

    public boolean isClean() {
        return totalDebits.compareTo(totalCredits) == 0 && drifted.isEmpty();
    }
}
