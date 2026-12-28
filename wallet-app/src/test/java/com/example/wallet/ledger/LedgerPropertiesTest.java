package com.example.wallet.ledger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import com.example.wallet.domain.Wallet;
import com.example.wallet.exception.InsufficientBalanceException;
import com.example.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import net.jqwik.api.*;
import net.jqwik.api.statistics.Statistics;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Invariants of the posting logic over random sequences of movements, with the repositories held in memory.
 * What Postgres itself enforces (locks, triggers, rollback) is covered by the database tests.
 */
class LedgerPropertiesTest {

    private static final int WALLETS = 3;

    enum Kind { CREDIT, DEBIT, TRANSFER }

    /** to is only used by transfers, and is never the same wallet as from. */
    record Move(Kind kind, int from, int to, BigDecimal amount) {}

    @Property
    void booksStayConsistent(@ForAll("moves") List<Move> moves) {
        Books books = new Books();
        BigDecimal[] model = IntStream.range(0, WALLETS).mapToObj(i -> bd("0.00")).toArray(BigDecimal[]::new);
        boolean overdraftTried = false;

        for (Move move : moves) {
            boolean affordable = move.kind() == Kind.CREDIT || model[move.from()].compareTo(move.amount()) >= 0;
            if (affordable) {
                books.apply(move);
                switch (move.kind()) {
                    case CREDIT -> model[move.from()] = model[move.from()].add(move.amount());
                    case DEBIT -> model[move.from()] = model[move.from()].subtract(move.amount());
                    case TRANSFER -> {
                        model[move.from()] = model[move.from()].subtract(move.amount());
                        model[move.to()] = model[move.to()].add(move.amount());
                    }
                }
            } else {
                int written = books.written.size();
                assertThrows(InsufficientBalanceException.class, () -> books.apply(move));
                assertEquals(written, books.written.size(), "a refused movement must write nothing");
                overdraftTried = true;
            }
        }

        // debits = credits, entry by entry (and therefore in total)
        for (UUID entry : books.written.stream().map(Books.Line::entry).distinct().toList()) {
            assertEquals(0, books.net(line -> line.entry().equals(entry)).signum(), "unbalanced entry");
        }
        for (int i = 0; i < WALLETS; i++) {
            BigDecimal cached = books.wallets.get(i).getBalance();
            assertTrue(cached.signum() >= 0, "negative wallet");
            assertEquals(model[i], cached, "cached balance");

            UUID account = books.walletAccount(i);
            BigDecimal running = bd("0.00");
            for (Books.Line line : books.written) {
                if (!line.account().equals(account)) continue;
                Posting p = line.posting();
                running = p.getDirection() == Direction.CREDIT ? running.add(p.getAmount()) : running.subtract(p.getAmount());
                assertEquals(running, p.getBalanceAfter(), "balance_after");
            }
            assertEquals(cached, running, "cached balance = sum of postings");
        }
        // money the platform has put into wallets is exactly what the adjustments account is out by
        assertEquals(total(model), books.ledger.balanceOf(SystemAccount.ADJUSTMENTS));

        Statistics.label("overdraft tried").collect(overdraftTried);
    }

    @Property
    void unbalancedEntriesWriteNothing(@ForAll("amounts") BigDecimal debit, @ForAll("amounts") BigDecimal credit) {
        Assume.that(debit.compareTo(credit) != 0);
        Books books = new Books();

        assertThrows(IllegalArgumentException.class, () -> books.post(
                JournalLine.debit(AccountRef.system(SystemAccount.ADJUSTMENTS), debit),
                JournalLine.credit(AccountRef.wallet(books.walletId(0)), credit)));

        assertEquals(List.of(), books.written);
        assertEquals(bd("0.00"), books.wallets.get(0).getBalance());
    }

    @Property
    void amountsFinerThanPaiseAreRefused(@ForAll("tooPrecise") BigDecimal amount) {
        Books books = new Books();

        assertThrows(IllegalArgumentException.class, () -> books.post(
                JournalLine.debit(AccountRef.system(SystemAccount.ADJUSTMENTS), amount),
                JournalLine.credit(AccountRef.wallet(books.walletId(0)), amount)));

        assertEquals(List.of(), books.written);
    }

    @Provide
    Arbitrary<List<Move>> moves() {
        Arbitrary<Integer> wallet = Arbitraries.integers().between(0, WALLETS - 1);
        Arbitrary<Integer> step = Arbitraries.integers().between(1, WALLETS - 1);
        return Combinators.combine(Arbitraries.of(Kind.class), wallet, step, amounts())
                .as((kind, from, offset, amount) -> new Move(kind, from, (from + offset) % WALLETS, amount))
                .list().ofMaxSize(40);
    }

    @Provide
    Arbitrary<BigDecimal> amounts() {
        return Arbitraries.bigDecimals().between(bd("0.01"), bd("500.00")).ofScale(2);
    }

    @Provide
    Arbitrary<BigDecimal> tooPrecise() {
        return Arbitraries.bigDecimals().between(bd("0.001"), bd("500.000")).ofScale(3);
    }

    private static BigDecimal bd(String s) { return new BigDecimal(s); }

    private static BigDecimal total(BigDecimal[] values) {
        return Arrays.stream(values).reduce(bd("0.00"), BigDecimal::add);
    }

    /** The real PostingService over in-memory repositories. */
    private static final class Books {

        record Line(UUID entry, UUID account, Posting posting) {}

        final List<Wallet> wallets = new ArrayList<>();
        final List<Account> accounts = new ArrayList<>();
        final List<Line> written = new ArrayList<>();
        final PostingService ledger;

        Books() {
            for (int i = 0; i < WALLETS; i++) wallets.add(withId(new Wallet(UUID.randomUUID())));
            Map<SystemAccount, AccountType> seeded = Map.of(SystemAccount.ADJUSTMENTS, AccountType.EXPENSE);
            seeded.forEach((code, type) -> {
                Account account = withId(new Account());
                ReflectionTestUtils.setField(account, "code", code.name());
                ReflectionTestUtils.setField(account, "type", type);
                accounts.add(account);
            });
            WalletRepository walletRepository = mock(WalletRepository.class, withSettings().stubOnly());
            when(walletRepository.findAllByIdInForUpdate(any())).thenAnswer(call -> {
                Collection<UUID> ids = call.getArgument(0);
                return wallets.stream().filter(w -> ids.contains(w.getId())).toList();
            });
            ledger = new PostingService(walletRepository, new Accounts(), entry -> withId(entry), new Postings());
        }

        UUID walletId(int i) { return wallets.get(i).getId(); }

        UUID walletAccount(int i) {
            return new Accounts().findByWalletId(walletId(i)).map(Account::getId).orElseGet(UUID::randomUUID); // none yet: no lines
        }

        /** Same line order as WalletOperations: the line that can overdraw comes first. */
        void apply(Move move) {
            AccountRef from = AccountRef.wallet(walletId(move.from()));
            AccountRef admin = AccountRef.system(SystemAccount.ADJUSTMENTS);
            switch (move.kind()) {
                case CREDIT -> post(JournalLine.credit(from, move.amount()), JournalLine.debit(admin, move.amount()));
                case DEBIT -> post(JournalLine.debit(from, move.amount()), JournalLine.credit(admin, move.amount()));
                case TRANSFER -> post(JournalLine.debit(from, move.amount()),
                        JournalLine.credit(AccountRef.wallet(walletId(move.to())), move.amount()));
            }
        }

        void post(JournalLine... lines) {
            ledger.post(new JournalRequest("TEST", UUID.randomUUID(), "MAIN", null, List.of(lines)));
        }

        /** Debits minus credits of the matching postings. */
        BigDecimal net(Predicate<Line> filter) {
            return written.stream().filter(filter)
                    .map(l -> l.posting().getDirection() == Direction.DEBIT
                            ? l.posting().getAmount() : l.posting().getAmount().negate())
                    .reduce(bd("0.00"), BigDecimal::add);
        }

        private static <T> T withId(T entity) {
            ReflectionTestUtils.setField(entity, "id", UUID.randomUUID());
            return entity;
        }

        private final class Accounts implements AccountRepository {

            @Override public Account save(Account account) {
                accounts.add(withId(account));
                return account;
            }

            @Override public Optional<Account> findByCode(String code) {
                return find("code", code);
            }

            @Override public Optional<Account> findByWalletId(UUID walletId) {
                return find("walletId", walletId);
            }

            private Optional<Account> find(String field, Object value) {
                return accounts.stream().filter(a -> value.equals(ReflectionTestUtils.getField(a, field))).findFirst();
            }
        }

        private final class Postings implements PostingRepository {

            @Override public Posting save(Posting posting) {
                UUID entry = (UUID) ReflectionTestUtils.getField(posting, "journalEntryId");
                written.add(new Line(entry, posting.getAccountId(), withId(posting)));
                return posting;
            }

            @Override public BigDecimal debitsMinusCredits(UUID accountId) {
                return net(l -> l.account().equals(accountId));
            }

            @Override public Page<WalletMovement> movements(UUID walletId, Pageable pageable) {
                throw new UnsupportedOperationException();
            }

            @Override public Optional<WalletMovement> movement(UUID walletId, String sourceType, UUID sourceId) {
                throw new UnsupportedOperationException();
            }
        }
    }
}
