package com.example.wallet.repository;

import com.example.wallet.domain.Adjustment;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Bare Repository marker, so there is no delete or update to call by accident. */
public interface AdjustmentRepository extends Repository<Adjustment, UUID> {

    Adjustment save(Adjustment adjustment);

    Optional<Adjustment> findByWalletIdAndIdempotencyKey(UUID walletId, String idempotencyKey);
}
