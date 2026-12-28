package com.example.wallet;

import static org.junit.jupiter.api.Assertions.*;

import com.example.wallet.ledger.ReconciliationReport;
import com.example.wallet.ledger.ReconciliationReport.WalletDrift;
import com.example.wallet.ledger.ReconciliationService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The books of the shared test database must always be clean, whatever the other tests did to it.
 * Drift is planted inside a transaction that is rolled back, so it never leaks into them.
 */
class ReconciliationTest extends AbstractIntegrationTest {

    @Autowired ReconciliationService reconciliation;
    @Autowired TransactionTemplate tx;

    @Test
    void booksAreCleanAfterNormalActivity() throws Exception {
        UUID a = fundedWallet("100.00");
        UUID b = newWallet();
        transfer(a, b, key(), "40.00");
        debit(b, key(), "15.00");

        ReconciliationReport report = reconciliation.reconcile();

        assertTrue(report.isClean(), report::toString);
    }

    @Test @DisplayName("a cached balance that was changed without a posting is reported")
    void cachedBalanceDriftIsReported() throws Exception {
        UUID funded = fundedWallet("10.00");
        UUID neverPosted = newWallet();

        tx.executeWithoutResult(status -> {
            jdbc.update("update wallets set balance = balance + 1 where id in (?, ?)", funded, neverPosted);

            ReconciliationReport report = reconciliation.reconcile();

            assertFalse(report.isClean());
            assertEquals(List.of(
                    new WalletDrift(funded, bd("11.00"), bd("10.00")),
                    new WalletDrift(neverPosted, bd("1.00"), bd("0.00"))).stream().sorted(
                            (x, y) -> x.walletId().toString().compareTo(y.walletId().toString())).toList(),
                    report.drifted());
            status.setRollbackOnly();
        });
    }

    @Test @DisplayName("debits that differ from credits are reported, even if the triggers were bypassed")
    void unequalTotalsAreReported() {
        tx.executeWithoutResult(status -> {
            jdbc.execute("set local session_replication_role = replica"); // skips triggers, superuser only
            jdbc.update("insert into postings (id, journal_entry_id, account_id, direction, amount) "
                            + "values (gen_random_uuid(), gen_random_uuid(), "
                            + "(select id from accounts where code = 'SUSPENSE'), 'DEBIT', 5.00)");

            ReconciliationReport report = reconciliation.reconcile();

            assertFalse(report.isClean());
            assertEquals(bd("5.00"), report.totalDebits().subtract(report.totalCredits()));
            status.setRollbackOnly();
        });
    }

    @Test @DisplayName("running while money is moving never reports false drift")
    void noFalseDriftUnderLoad() throws Exception {
        UUID a = fundedWallet("1000.00");
        UUID b = fundedWallet("1000.00");
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<?>> moves = IntStream.range(0, 100)
                    .<Future<?>>mapToObj(i -> pool.submit(() -> {
                        transfer(i % 2 == 0 ? a : b, i % 2 == 0 ? b : a, key(), "1.00");
                        return null;
                    }))
                    .toList();
            do {
                ReconciliationReport report = reconciliation.reconcile();
                assertTrue(report.isClean(), report::toString);
            } while (!moves.stream().allMatch(Future::isDone));
            for (Future<?> move : moves) move.get();
        } finally {
            pool.shutdownNow();
        }
    }

    private static BigDecimal bd(String s) { return new BigDecimal(s); }
}
