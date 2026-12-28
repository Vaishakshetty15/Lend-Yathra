package com.example.wallet.ledger;

import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

interface AccountRepository extends Repository<Account, UUID> {

    Account save(Account account);

    Optional<Account> findByCode(String code);

    Optional<Account> findByWalletId(UUID walletId);
}
