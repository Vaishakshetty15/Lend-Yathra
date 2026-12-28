package com.example.wallet;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import com.example.wallet.dto.AdjustmentResponse;
import com.example.wallet.dto.TransferResponse;
import com.example.wallet.exception.InsufficientBalanceException;
import com.example.wallet.ledger.Direction;
import com.example.wallet.service.WalletService;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Concurrency tests against real Postgres, through the real Spring proxies and transactions.
 * Threads are released together by a latch to maximise overlap. A 60s cap per task turns a hang into a failure.
 */
class ConcurrencyTest extends AbstractIntegrationTest {

    @Autowired WalletService service;
    @Autowired DataSource dataSource;

    private static final List<String> SUMMARY = Collections.synchronizedList(new ArrayList<>());

    // ---------- (a) parallel debits never overdraw ----------

    @Test @DisplayName("(a) 50 parallel debits of 3.00 on 100.00: exactly 33 succeed, final balance 1.00, never negative")
    void parallelDebitsNeverOverdraw() throws Exception {
        UUID w = wallet("100.00");

        List<Outcome<AdjustmentResponse>> results = race(50, i -> () -> service.adjust(w, Direction.DEBIT, bd("3.00"), REASON, "debit-" + i));

        long ok = results.stream().filter(Outcome::ok).count();
        long rejected = results.stream().filter(r -> r.error() instanceof InsufficientBalanceException).count();
        assertEquals(33, ok, "floor(100 / 3) debits must succeed");
        assertEquals(17, rejected, "every other debit must fail with insufficient balance, nothing else");
        assertBalance(w, "1.00");
        assertReconciles(w);

        // Strong serialization proof: each successful debit saw a different starting balance.
        // A lost update would show up as two debits with the same balance_after.
        Integer distinct = jdbc.queryForObject(
                "select count(distinct p.balance_after) from postings p join accounts a on a.id = p.account_id "
                        + "where a.wallet_id = ? and p.direction = 'DEBIT'", Integer.class, w);
        assertEquals(33, distinct);

        SUMMARY.add("(a) 50 x debit 3.00 on 100.00 -> %d ok, %d rejected 422, final 1.00, 33 distinct balance_after, ledger reconciles"
                .formatted(ok, rejected));
    }

    // ---------- (b) opposite-direction transfers do not deadlock ----------

    @Test @DisplayName("(b) 100 simultaneous A->B and B->A transfers all complete: no deadlock, money conserved")
    void oppositeTransfersNoDeadlock() throws Exception {
        UUID a = wallet("1000.00");
        UUID b = wallet("1000.00");
        long deadlocksBefore = pgDeadlocks();

        // even i: A->B, odd i: B->A. Without ordered locking this is the classic deadlock pattern.
        List<Outcome<TransferResponse>> results = race(100, i -> () -> i % 2 == 0
                ? service.transfer(a, b, bd("1.00"), "ab-" + i)
                : service.transfer(b, a, bd("1.00"), "ba-" + i));

        List<Throwable> errors = results.stream().map(Outcome::error).filter(Objects::nonNull).toList();
        assertTrue(errors.isEmpty(), "no transfer may fail; got: " + errors);
        assertBalance(a, "1000.00"); // 50 out, 50 in
        assertBalance(b, "1000.00");
        assertReconciles(a);
        assertReconciles(b);
        // Can only under-count (stats flush lazily), so this never false-fails; the error check above is primary.
        assertEquals(deadlocksBefore, pgDeadlocks(), "Postgres must not have detected any deadlock");

        SUMMARY.add("(b) 100 x transfer 1.00 (50 A->B, 50 B->A) -> 100 ok, 0 errors, 0 deadlocks, A=B=1000.00, ledger reconciles");
    }

    // ---------- (c) same Idempotency-Key in parallel => exactly one ledger entry ----------

    @Test @DisplayName("(c1) 20 parallel credits with the SAME key: one ledger row, all 20 get the identical response")
    void sameKeyParallelCredit() throws Exception {
        UUID w = wallet(null);
        String key = "same-" + UUID.randomUUID();

        List<Outcome<AdjustmentResponse>> results = race(20, i -> () -> service.adjust(w, Direction.CREDIT, bd("10.00"), REASON, key));

        assertTrue(results.stream().allMatch(Outcome::ok), "all requests must succeed: " + results);
        Set<AdjustmentResponse> distinctResponses = results.stream().map(Outcome::value).collect(Collectors.toSet());
        assertEquals(1, distinctResponses.size(), "every caller must see the same original result");
        assertEquals(1, jdbc.queryForObject("select count(*) from adjustments where wallet_id = ?", Integer.class, w));
        assertEquals(1, ledgerRows(w));
        assertBalance(w, "10.00"); // credited once, not 20 times
        assertReconciles(w);

        SUMMARY.add("(c1) 20 x credit 10.00, same key -> 20 ok, 1 distinct response, 1 ledger row, balance 10.00");
    }

    @Test @DisplayName("(c2) 20 parallel transfers with the SAME key: money moves once, one transferId")
    void sameKeyParallelTransfer() throws Exception {
        UUID a = wallet("100.00");
        UUID b = wallet(null);
        String key = "same-" + UUID.randomUUID();

        List<Outcome<TransferResponse>> results = race(20, i -> () -> service.transfer(a, b, bd("5.00"), key));

        assertTrue(results.stream().allMatch(Outcome::ok), "all requests must succeed: " + results);
        Set<UUID> transferIds = results.stream().map(r -> r.value().transferId()).collect(Collectors.toSet());
        assertEquals(1, transferIds.size());
        assertEquals(2, jdbc.queryForObject("select count(*) from postings p "
                        + "join journal_entries e on e.id = p.journal_entry_id where e.source_id = ?",
                Integer.class, transferIds.iterator().next()));
        assertBalance(a, "95.00");
        assertBalance(b, "5.00");
        assertReconciles(a);
        assertReconciles(b);

        SUMMARY.add("(c2) 20 x transfer 5.00, same key -> 20 ok, 1 transferId, 2 postings, A=95.00 B=5.00");
    }

    // ---------- (d) the unique-constraint fallback path, forced deterministically ----------

    /**
     * In normal flow the wallet row lock serializes same-key requests, so the DataIntegrityViolationException
     * catch in WalletService never fires. Here a raw JDBC "rogue writer" inserts a transfer with the key WITHOUT
     * taking the wallet lock and holds its transaction open. Our request passes the lookup (row not yet
     * committed), blocks on the unique index, and gets 23505 when the rogue commits. WalletService must then
     * return the stored result from a fresh transaction instead of a 500.
     */
    @Test @DisplayName("(d) unique-constraint race (lock bypassed) resolves to the stored result, money not moved twice")
    void uniqueConstraintRaceFallback() throws Exception {
        UUID a = wallet("100.00");
        UUID b = wallet(null);
        String key = "rogue-" + UUID.randomUUID();
        UUID rogueTransferId = UUID.randomUUID();
        ExecutorService pool = Executors.newSingleThreadExecutor();

        try (Connection rogue = dataSource.getConnection()) {
            rogue.setAutoCommit(false);
            try (PreparedStatement ps = rogue.prepareStatement(
                    "insert into transfers(id, from_wallet_id, to_wallet_id, amount, idempotency_key, created_at)"
                            + " values (?, ?, ?, 10.00, ?, now())")) {
                ps.setObject(1, rogueTransferId);
                ps.setObject(2, a);
                ps.setObject(3, b);
                ps.setString(4, key);
                ps.executeUpdate();
            }

            Future<TransferResponse> ours = pool.submit(() -> service.transfer(a, b, bd("10.00"), key));
            awaitSomeoneBlockedOnLock(); // our INSERT is now waiting on the rogue's uncommitted row
            rogue.commit();

            TransferResponse r = ours.get(10, SECONDS);
            assertEquals(rogueTransferId, r.transferId(), "must return the row that won the race");
        } finally {
            pool.shutdownNow();
        }
        // The rogue only wrote a transfer row; what matters is that OUR request rolled back and moved nothing.
        assertBalance(a, "100.00");
        assertBalance(b, "0.00");
        assertReconciles(a);
        assertReconciles(b);

        SUMMARY.add("(d) lock bypassed, unique violation at commit -> caught on uq_transfer_idem, stored row returned");
    }

    @AfterAll
    static void printSummary() {
        System.out.println("\n================ CONCURRENCY SUMMARY ================");
        SUMMARY.stream().sorted().forEach(s -> System.out.println("  PASS " + s));
        System.out.println("=====================================================\n");
    }

    // ---------- helpers ----------

    record Outcome<T>(T value, Throwable error) {
        boolean ok() { return error == null; }
    }

    /** Submits n tasks, releases them at the same instant, and collects each result or exception. */
    private static <T> List<Outcome<T>> race(int n, IntFunction<Callable<T>> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                Callable<T> c = task.apply(i);
                futures.add(pool.submit(() -> { start.await(); return c.call(); }));
            }
            start.countDown();
            List<Outcome<T>> out = new ArrayList<>();
            for (Future<T> f : futures) {
                try {
                    out.add(new Outcome<>(f.get(60, SECONDS), null)); // TimeoutException => test fails (hang)
                } catch (ExecutionException e) {
                    out.add(new Outcome<>(null, e.getCause()));
                }
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private UUID wallet(String initial) {
        UUID w = service.createWallet(UUID.randomUUID()).walletId();
        if (initial != null) service.adjust(w, Direction.CREDIT, bd(initial), REASON, "seed-" + UUID.randomUUID());
        return w;
    }

    private void assertBalance(UUID w, String expected) {
        BigDecimal actual = service.getBalance(w).balance();
        assertEquals(0, bd(expected).compareTo(actual), "balance of " + w + " was " + actual);
        assertTrue(actual.signum() >= 0);
    }

    /** Ledger is the source of truth: the wallet's postings must add up to the stored balance. */
    private void assertReconciles(UUID w) {
        BigDecimal ledgerSum = jdbc.queryForObject("""
                select coalesce(sum(case when p.direction = 'CREDIT' then p.amount else -p.amount end), 0)
                from postings p join accounts a on a.id = p.account_id where a.wallet_id = ?""", BigDecimal.class, w);
        assertEquals(0, ledgerSum.compareTo(service.getBalance(w).balance()), "ledger does not reconcile for " + w);
    }

    private long pgDeadlocks() {
        return jdbc.queryForObject("select deadlocks from pg_stat_database where datname = current_database()", Long.class);
    }

    private void awaitSomeoneBlockedOnLock() throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Integer waiting = jdbc.queryForObject("select count(*) from pg_stat_activity "
                    + "where datname = current_database() and wait_event_type = 'Lock'", Integer.class);
            if (waiting > 0) return;
            Thread.sleep(50);
        }
        fail("our request never blocked on the rogue row; the race was not reproduced");
    }

    private static BigDecimal bd(String s) { return new BigDecimal(s); }
}
