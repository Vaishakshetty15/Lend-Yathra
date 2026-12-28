package com.example.wallet.ledger;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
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

    String MOVEMENTS = """
            select new com.example.wallet.ledger.WalletMovement(
                       p.id, e.sourceType, e.sourceId, p.direction, p.amount, p.balanceAfter, p.createdAt)
            from Posting p
            join JournalEntry e on e.id = p.journalEntryId
            join Account a on a.id = p.accountId
            where a.walletId = :walletId""";

    // id breaks ties so page order is stable when two postings share a timestamp
    @Query(value = MOVEMENTS + " order by p.createdAt desc, p.id desc",
            countQuery = "select count(p) from Posting p join Account a on a.id = p.accountId where a.walletId = :walletId")
    Page<WalletMovement> movements(@Param("walletId") UUID walletId, Pageable pageable);

    @Query(MOVEMENTS + " and e.sourceType = :sourceType and e.sourceId = :sourceId")
    Optional<WalletMovement> movement(@Param("walletId") UUID walletId, @Param("sourceType") String sourceType,
                                      @Param("sourceId") UUID sourceId);
}
