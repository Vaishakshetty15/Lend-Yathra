package com.example.wallet.ledger;

public enum AccountType {
    ASSET,
    LIABILITY,
    INCOME,
    EXPENSE;

    /** The side that increases the balance: debit for assets and expenses, credit for the rest. */
    public boolean isDebitNormal() {
        return this == ASSET || this == EXPENSE;
    }
}
