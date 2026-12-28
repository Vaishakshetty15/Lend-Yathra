package com.example.wallet.ledger;

import java.math.BigDecimal;

public record JournalLine(AccountRef account, Direction direction, BigDecimal amount) {

    public static JournalLine debit(AccountRef account, BigDecimal amount) {
        return new JournalLine(account, Direction.DEBIT, amount);
    }

    public static JournalLine credit(AccountRef account, BigDecimal amount) {
        return new JournalLine(account, Direction.CREDIT, amount);
    }
}
