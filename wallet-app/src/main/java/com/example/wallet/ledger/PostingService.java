package com.example.wallet.ledger;

import com.example.wallet.domain.Wallet;
import com.example.wallet.exception.WalletNotFoundException;
import com.example.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only writer of the ledger, and how the rest of the app reads it.
 *
 * Wallet accounts have a cached balance on the wallet row, updated here under a row lock (all wallets of an
 * entry locked together, in id order). System accounts are never locked and cache nothing: every movement
 * touches one of them, so a lock there would serialize the whole platform.
 *
 * Joins the caller's transaction, so a business operation and its postings commit or fail together.
 */
@Service
public class PostingService {

    private final WalletRepository wallets;
    private final AccountRepository accounts;
    private final JournalEntryRepository entries;
    private final PostingRepository postings;

    PostingService(WalletRepository wallets, AccountRepository accounts, JournalEntryRepository entries,
                   PostingRepository postings) {
        this.wallets = wallets;
        this.accounts = accounts;
        this.entries = entries;
        this.postings = postings;
    }

    @Transactional
    public PostedEntry post(JournalRequest request) {
        List<JournalLine> lines = request.lines();
        requireBalanced(lines);
        Map<UUID, Wallet> locked = lockWallets(lines);

        // Work out every line first, so an overdraft fails before anything is written.
        List<Resolved> resolved = new ArrayList<>();
        for (JournalLine line : lines) {
            BigDecimal amount = line.amount().setScale(2);
            resolved.add(switch (line.account()) {
                case AccountRef.CustomerWallet(UUID walletId) -> {
                    Wallet wallet = locked.get(walletId);
                    if (line.direction() == Direction.CREDIT) wallet.credit(amount);
                    else wallet.debit(amount);
                    yield new Resolved(walletAccountId(walletId), line.direction(), amount, wallet.getBalance());
                }
                case AccountRef.Internal(SystemAccount system) ->
                        new Resolved(systemAccount(system).getId(), line.direction(), amount, null);
            });
        }

        UUID entryId = entries.save(new JournalEntry(
                request.sourceType(), request.sourceId(), request.purpose(), request.description())).getId();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        return new PostedEntry(entryId, resolved.stream()
                .map(r -> postings.save(new Posting(
                        entryId, r.accountId(), r.direction(), r.amount(), r.balanceAfter(), now)))
                .toList());
    }

    /** Balance of a system account, derived from its postings, positive on the account's normal side. */
    @Transactional(readOnly = true)
    public BigDecimal balanceOf(SystemAccount system) {
        Account account = systemAccount(system);
        BigDecimal net = postings.debitsMinusCredits(account.getId()).setScale(2);
        return account.getType().isDebitNormal() ? net : net.negate();
    }

    /** A wallet's postings, newest first. The pageable's sort is ignored. */
    @Transactional(readOnly = true)
    public Page<WalletMovement> history(UUID walletId, Pageable pageable) {
        return postings.movements(walletId, pageable);
    }

    /** What one operation did to one wallet. */
    @Transactional(readOnly = true)
    public Optional<WalletMovement> movement(UUID walletId, String sourceType, UUID sourceId) {
        return postings.movement(walletId, sourceType, sourceId);
    }

    private record Resolved(UUID accountId, Direction direction, BigDecimal amount, BigDecimal balanceAfter) {}

    /**
     * Callers are our own code, so a bad entry is a bug rather than bad input. The DB checks the balance
     * too, but it would silently round a third decimal place, so that has to be caught here.
     */
    private static void requireBalanced(List<JournalLine> lines) {
        BigDecimal net = BigDecimal.ZERO;
        for (JournalLine line : lines) {
            BigDecimal amount = line.amount();
            if (amount.signum() <= 0 || amount.scale() > 2) {
                throw new IllegalArgumentException("Posting amount must be positive with at most 2 decimals: " + amount);
            }
            net = line.direction() == Direction.DEBIT ? net.add(amount) : net.subtract(amount);
        }
        if (lines.isEmpty() || net.signum() != 0) {
            throw new IllegalArgumentException("Journal entry is not balanced: debits - credits = " + net);
        }
    }

    private Map<UUID, Wallet> lockWallets(List<JournalLine> lines) {
        List<UUID> ids = lines.stream()
                .map(JournalLine::account)
                .filter(AccountRef.CustomerWallet.class::isInstance)
                .map(a -> ((AccountRef.CustomerWallet) a).walletId())
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Wallet> locked = wallets.findAllByIdInForUpdate(ids).stream()
                .collect(Collectors.toMap(Wallet::getId, Function.identity()));
        ids.stream().filter(id -> !locked.containsKey(id)).findFirst().ifPresent(id -> {
            throw new WalletNotFoundException(id);
        });
        return locked;
    }

    /** Created on first use. No race: the caller holds the wallet's row lock. */
    private UUID walletAccountId(UUID walletId) {
        return accounts.findByWalletId(walletId)
                .orElseGet(() -> accounts.save(Account.forWallet(walletId)))
                .getId();
    }

    private Account systemAccount(SystemAccount system) {
        return accounts.findByCode(system.name())
                .orElseThrow(() -> new IllegalStateException("System account not seeded: " + system));
    }
}
