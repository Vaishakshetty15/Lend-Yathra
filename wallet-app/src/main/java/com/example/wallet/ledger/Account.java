package com.example.wallet.ledger;

import jakarta.persistence.*;
import java.util.UUID;

/** A ledger account: either a system account (code) or a customer's wallet (walletId). */
@Entity
@Table(name = "accounts")
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(updatable = false)
    private String code;

    @Column(name = "wallet_id", updatable = false)
    private UUID walletId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false)
    private AccountType type;

    protected Account() {} // JPA

    static Account forWallet(UUID walletId) {
        Account a = new Account();
        a.walletId = walletId;
        a.type = AccountType.LIABILITY; // a customer's balance is money we owe them
        return a;
    }

    public UUID getId() { return id; }
    public AccountType getType() { return type; }
}
