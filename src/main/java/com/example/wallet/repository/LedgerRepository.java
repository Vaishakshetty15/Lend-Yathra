package com.example.wallet.repository;

import com.example.wallet.domain.LedgerEntry;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.Repository;

/**
 * Append-only by construction: extends the bare Repository marker, so only the methods declared here
 * exist. There is no delete or update to call by accident.
 * NOTE: raw SQL could still UPDATE/DELETE; a DB trigger would close that gap.
 */
public interface LedgerRepository extends Repository<LedgerEntry, java.util.UUID> {

    LedgerEntry save(LedgerEntry entry);

    Page<LedgerEntry> findByWalletId(UUID walletId, Pageable pageable);

    Optional<LedgerEntry> findByWalletIdAndIdempotencyKey(UUID walletId, String idempotencyKey);
}
