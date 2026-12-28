package com.example.wallet.ledger;

/** Accounts the platform itself owns. Each one is seeded by V2 and looked up by its name. */
public enum SystemAccount {
    BANK_SETTLEMENT,
    PAYOUTS_IN_TRANSIT,
    LOAN_RECEIVABLE,
    INTEREST_INCOME,
    FEE_INCOME,
    GST_PAYABLE,
    SUSPENSE,
    ADJUSTMENTS
}
