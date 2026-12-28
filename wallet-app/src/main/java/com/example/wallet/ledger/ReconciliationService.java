package com.example.wallet.ledger;

import com.example.wallet.ledger.ReconciliationReport.WalletDrift;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Checks what the database can't enforce per row: that the books still agree with each other.
 * Read-only. It reports drift and never repairs it, because a silent fix would hide the bug that caused it.
 */
@Service
public class ReconciliationService {

    private final JdbcClient jdbc;

    ReconciliationService(JdbcClient jdbc) { this.jdbc = jdbc; }

    // REPEATABLE_READ: both queries see the same snapshot, so money moving meanwhile can't look like drift.
    // NOTE: scans every posting. Fine at this size; at real scale, reconcile incrementally from snapshots.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReconciliationReport reconcile() {
        List<WalletDrift> drifted = jdbc.sql("""
                        select w.id, w.balance,
                               coalesce(sum(case when p.direction = 'CREDIT' then p.amount else -p.amount end), 0.00) as posted
                        from wallets w
                        left join accounts a on a.wallet_id = w.id
                        left join postings p on p.account_id = a.id
                        group by w.id, w.balance
                        having w.balance <> coalesce(sum(case when p.direction = 'CREDIT' then p.amount else -p.amount end), 0)
                        order by w.id""")
                .query((row, n) -> new WalletDrift(row.getObject("id", UUID.class),
                        row.getBigDecimal("balance"), row.getBigDecimal("posted")))
                .list();
        return jdbc.sql("""
                        select coalesce(sum(amount) filter (where direction = 'DEBIT'), 0.00)  as debits,
                               coalesce(sum(amount) filter (where direction = 'CREDIT'), 0.00) as credits
                        from postings""")
                .query((row, n) -> new ReconciliationReport(
                        row.getBigDecimal("debits"), row.getBigDecimal("credits"), drifted))
                .single();
    }
}
