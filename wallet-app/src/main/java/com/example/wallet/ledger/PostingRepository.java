package com.example.wallet.ledger;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

interface PostingRepository extends Repository<Posting, UUID> {

    Posting save(Posting posting);

    // NOTE: sums every posting of the account. Fine at this size; snapshots would bound it at real scale.
    @Query("""
            select coalesce(sum(case when p.direction = com.example.wallet.ledger.Direction.DEBIT
                                     then p.amount else -p.amount end), 0)
            from Posting p where p.accountId = :accountId""")
    BigDecimal debitsMinusCredits(@Param("accountId") UUID accountId);
}
