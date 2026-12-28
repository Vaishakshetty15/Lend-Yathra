package com.example.wallet;

import static com.example.wallet.ledger.AccountRef.system;
import static com.example.wallet.ledger.AccountRef.wallet;
import static com.example.wallet.ledger.SystemAccount.ADJUSTMENTS;
import static com.example.wallet.ledger.SystemAccount.BANK_SETTLEMENT;
import static com.example.wallet.ledger.SystemAccount.FEE_INCOME;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import com.example.wallet.exception.InsufficientBalanceException;
import com.example.wallet.exception.WalletNotFoundException;
import com.example.wallet.ledger.AccountRef;
import com.example.wallet.ledger.JournalLine;
import com.example.wallet.ledger.JournalRequest;
import com.example.wallet.ledger.PostedEntry;
import com.example.wallet.ledger.Posting;
import com.example.wallet.ledger.PostingService;
import com.example.wallet.ledger.SystemAccount;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

class PostingServiceTest extends AbstractIntegrationTest {

    @Autowired PostingService ledger;
    @Autowired TransactionTemplate tx;

    // ---------- what gets written ----------

    @Test @DisplayName("wallet-to-wallet: both cached balances move and each posting records its balance_after")
    void transferBetweenWallets() throws Exception {
        UUID a = funded("100.00");
        UUID b = newWallet();

        PostedEntry entry = post(dr(wallet(a), bd("30")), cr(wallet(b), bd("30")));

        assertEquals(List.of(bd("70.00"), bd("30.00")),
                entry.postings().stream().map(Posting::getBalanceAfter).toList());
        assertWallet(a, "70.00");
        assertWallet(b, "30.00");
    }

    @Test @DisplayName("system accounts keep no running balance: it is derived from postings, on the normal side")
    void systemBalancesAreDerived() throws Exception {
        UUID w = newWallet();
        BigDecimal bank = ledger.balanceOf(BANK_SETTLEMENT);
        BigDecimal fees = ledger.balanceOf(FEE_INCOME);

        PostedEntry deposit = post(dr(system(BANK_SETTLEMENT), bd("50.00")), cr(wallet(w), bd("50.00")));
        post(dr(wallet(w), bd("5.00")), cr(system(FEE_INCOME), bd("5.00")));

        assertNull(deposit.postings().get(0).getBalanceAfter());
        assertEquals(bank.add(bd("50.00")), ledger.balanceOf(BANK_SETTLEMENT)); // asset: debit raises it
        assertEquals(fees.add(bd("5.00")), ledger.balanceOf(FEE_INCOME));       // income: credit raises it
        assertWallet(w, "45.00");
    }

    @Test @DisplayName("several lines on one wallet run in order, against a single account")
    void repeatedWalletLines() throws Exception {
        UUID w = newWallet();

        PostedEntry entry = post(
                dr(system(BANK_SETTLEMENT), bd("100.00")), cr(wallet(w), bd("100.00")),
                dr(wallet(w), bd("4.72")), cr(system(FEE_INCOME), bd("4.72")));

        assertEquals(bd("95.28"), entry.postings().get(2).getBalanceAfter());
        assertEquals(entry.postings().get(1).getAccountId(), entry.postings().get(2).getAccountId());
        assertWallet(w, "95.28");
    }

    // ---------- nothing is written when an entry is refused ----------

    @Test
    void overdraftWritesNothing() throws Exception {
        UUID a = funded("10.00");
        UUID b = newWallet();
        UUID source = UUID.randomUUID();

        assertThrows(InsufficientBalanceException.class,
                () -> ledger.post(request(source, dr(wallet(a), bd("10.01")), cr(wallet(b), bd("10.01")))));

        assertEquals(0, entries(source));
        assertWallet(a, "10.00");
        assertWallet(b, "0.00");
    }

    @Test
    void malformedEntriesAreRefused() throws Exception {
        UUID w = funded("10.00");
        List<List<JournalLine>> bad = List.of(
                List.of(),
                List.of(cr(wallet(w), bd("1.00"))),
                List.of(dr(system(ADJUSTMENTS), bd("2.00")), cr(wallet(w), bd("1.00"))),
                List.of(dr(system(ADJUSTMENTS), bd("0.00")), cr(wallet(w), bd("0.00"))),
                List.of(dr(system(ADJUSTMENTS), bd("-1.00")), cr(wallet(w), bd("-1.00"))),
                // NUMERIC(19,2) would round this instead of rejecting it
                List.of(dr(system(ADJUSTMENTS), bd("1.005")), cr(wallet(w), bd("1.005"))));

        for (List<JournalLine> lines : bad) {
            UUID source = UUID.randomUUID();
            assertThrows(IllegalArgumentException.class,
                    () -> ledger.post(new JournalRequest("TEST", source, "MAIN", null, lines)), lines::toString);
            assertEquals(0, entries(source));
        }
        assertWallet(w, "10.00");
    }

    @Test
    void unknownWalletIsRefused() {
        assertThrows(WalletNotFoundException.class,
                () -> post(dr(system(ADJUSTMENTS), bd("1.00")), cr(wallet(UUID.randomUUID()), bd("1.00"))));
    }

    @Test @DisplayName("posting the same source twice fails and leaves the balance moved once")
    void sameSourcePostsOnce() throws Exception {
        UUID w = newWallet();
        JournalRequest deposit = request(UUID.randomUUID(),
                dr(system(BANK_SETTLEMENT), bd("20.00")), cr(wallet(w), bd("20.00")));

        ledger.post(deposit);
        assertThrows(DataIntegrityViolationException.class, () -> ledger.post(deposit));

        assertWallet(w, "20.00");
    }

    @Test @DisplayName("a caller's rollback takes the postings and the cached balance with it")
    void joinsCallersTransaction() throws Exception {
        UUID w = funded("10.00");
        UUID source = UUID.randomUUID();

        tx.executeWithoutResult(status -> {
            ledger.post(request(source, dr(wallet(w), bd("4.00")), cr(system(FEE_INCOME), bd("4.00"))));
            status.setRollbackOnly();
        });

        assertEquals(0, entries(source));
        assertWallet(w, "10.00");
    }

    // ---------- concurrency ----------

    @Test @DisplayName("50 parallel debits of 3.00 on 100.00: exactly 33 post")
    void parallelDebitsNeverOverdraw() throws Exception {
        UUID w = funded("100.00");
        List<Throwable> errors = race(50,
                i -> post(dr(wallet(w), bd("3.00")), cr(system(FEE_INCOME), bd("3.00"))));

        assertEquals(17, errors.size());
        assertTrue(errors.stream().allMatch(e -> e instanceof InsufficientBalanceException), errors::toString);
        assertWallet(w, "1.00");
    }

    @Test @DisplayName("opposite-direction entries in parallel do not deadlock")
    void oppositeEntriesNoDeadlock() throws Exception {
        UUID a = funded("100.00");
        UUID b = funded("100.00");

        List<Throwable> errors = race(100, i -> {
            UUID from = i % 2 == 0 ? a : b;
            UUID to = i % 2 == 0 ? b : a;
            post(dr(wallet(from), bd("1.00")), cr(wallet(to), bd("1.00")));
        });

        assertEquals(List.of(), errors);
        assertWallet(a, "100.00");
        assertWallet(b, "100.00");
    }

    @Test @DisplayName("an open transaction on a system account does not block other wallets using it")
    void systemAccountsAreNotLocked() throws Exception {
        UUID first = newWallet();
        UUID second = newWallet();
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<?> open = pool.submit(() -> tx.executeWithoutResult(status -> {
                post(dr(system(BANK_SETTLEMENT), bd("1.00")), cr(wallet(first), bd("1.00")));
                ledger.balanceOf(BANK_SETTLEMENT); // querying postings flushes our inserts to the DB
                written.countDown();
                await(release);
            }));
            assertTrue(written.await(10, SECONDS));

            // Would hit the 5s lock_timeout or this 3s limit if the system account row were locked.
            pool.submit(() -> post(dr(system(BANK_SETTLEMENT), bd("2.00")), cr(wallet(second), bd("2.00"))))
                    .get(3, SECONDS);

            release.countDown();
            open.get(10, SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertWallet(first, "1.00");
        assertWallet(second, "2.00");
    }

    // ---------- helpers ----------

    private static BigDecimal bd(String s) { return new BigDecimal(s); }

    // short names: the base class already has debit/credit helpers for the HTTP API
    private static JournalLine dr(AccountRef account, BigDecimal amount) { return JournalLine.debit(account, amount); }
    private static JournalLine cr(AccountRef account, BigDecimal amount) { return JournalLine.credit(account, amount); }

    private JournalRequest request(UUID source, JournalLine... lines) {
        return new JournalRequest("TEST", source, "MAIN", null, List.of(lines));
    }

    private PostedEntry post(JournalLine... lines) {
        return ledger.post(request(UUID.randomUUID(), lines));
    }

    private UUID funded(String amount) throws Exception {
        UUID w = newWallet();
        post(dr(system(BANK_SETTLEMENT), bd(amount)), cr(wallet(w), bd(amount)));
        return w;
    }

    private int entries(UUID source) {
        return jdbc.queryForObject("select count(*) from journal_entries where source_id = ?", Integer.class, source);
    }

    /** The cached balance must be what was expected AND what the wallet's postings add up to. */
    private void assertWallet(UUID w, String expected) {
        BigDecimal cached = jdbc.queryForObject("select balance from wallets where id = ?", BigDecimal.class, w);
        BigDecimal posted = jdbc.queryForObject("""
                select coalesce(sum(case when p.direction = 'CREDIT' then p.amount else -p.amount end), 0.00)
                from postings p join accounts a on a.id = p.account_id where a.wallet_id = ?""", BigDecimal.class, w);
        assertEquals(bd(expected), cached, "cached balance");
        assertEquals(0, cached.compareTo(posted), () -> "cached " + cached + " but postings give " + posted);
    }

    /** Releases n tasks together and returns whatever they threw. */
    private static List<Throwable> race(int n, IntConsumer task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> futures = IntStream.range(0, n)
                    .<Future<?>>mapToObj(i -> pool.submit(() -> { await(start); task.accept(i); }))
                    .toList();
            start.countDown();
            List<Throwable> errors = new ArrayList<>();
            for (Future<?> f : futures) {
                try {
                    f.get(60, SECONDS);
                } catch (ExecutionException e) {
                    errors.add(e.getCause());
                }
            }
            return errors;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, SECONDS)) throw new IllegalStateException("latch not released");
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
