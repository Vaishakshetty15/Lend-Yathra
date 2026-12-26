package com.example.wallet.repository;

import com.example.wallet.domain.Wallet;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WalletRepository extends JpaRepository<Wallet, UUID> {

    boolean existsByUserId(UUID userId);

    /** SELECT ... FOR UPDATE: blocks other writers of this wallet until our transaction ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Wallet w where w.id = :id")
    Optional<Wallet> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Locks both transfer wallets in ONE query, in id order. Postgres applies the row locks after the
     * sort, so every transfer acquires locks in the same global order: A->B and B->A cannot deadlock.
     * Ordering is done by the DB, not Java (UUID.compareTo uses signed longs, which orders differently).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w from Wallet w where w.id in :ids order by w.id")
    List<Wallet> findAllByIdInForUpdate(@Param("ids") Collection<UUID> ids);
}
