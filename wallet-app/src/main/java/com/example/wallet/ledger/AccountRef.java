package com.example.wallet.ledger;

import java.util.UUID;

/** Names the account a journal line hits, without the caller needing to know account ids. */
public sealed interface AccountRef {

    record CustomerWallet(UUID walletId) implements AccountRef {}

    record Internal(SystemAccount account) implements AccountRef {}

    static AccountRef wallet(UUID walletId) { return new CustomerWallet(walletId); }

    static AccountRef system(SystemAccount account) { return new Internal(account); }
}
