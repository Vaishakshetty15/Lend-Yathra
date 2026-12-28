package com.example.wallet.repository;

import com.example.wallet.domain.Transfer;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.repository.Repository;

/** Bare Repository marker, so there is no delete or update to call by accident. */
public interface TransferRepository extends Repository<Transfer, UUID> {

    Transfer save(Transfer transfer);

    Optional<Transfer> findByFromWalletIdAndIdempotencyKey(UUID fromWalletId, String idempotencyKey);

    List<Transfer> findByIdIn(Collection<UUID> ids);
}
