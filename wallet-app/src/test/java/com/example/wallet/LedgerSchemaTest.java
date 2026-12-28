package com.example.wallet;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** The ledger rules Postgres enforces on its own, exercised with plain SQL. */
class LedgerSchemaTest extends AbstractIntegrationTest {

    @Autowired TransactionTemplate tx;

    @Test @DisplayName("system accounts are seeded with their types")
    void systemAccountsSeeded() {
        Map<String, String> accounts = jdbc.queryForList("select code, type from accounts where code is not null")
                .stream().collect(Collectors.toMap(r -> (String) r.get("code"), r -> (String) r.get("type")));
        assertEquals(Map.of(
                "BANK_SETTLEMENT", "ASSET", "PAYOUTS_IN_TRANSIT", "LIABILITY", "LOAN_RECEIVABLE", "ASSET",
                "INTEREST_INCOME", "INCOME", "FEE_INCOME", "INCOME", "GST_PAYABLE", "LIABILITY",
                "SUSPENSE", "LIABILITY", "ADJUSTMENTS", "EXPENSE"), accounts);
    }

    // ---------- balance rule ----------

    @Test
    void balancedEntryCommits() {
        UUID entry = balancedEntry();
        assertEquals(2, postingCount(entry));
    }

    @Test @DisplayName("a split entry (one debit, two credits) that sums to zero commits")
    void splitEntryCommits() {
        UUID entry = UUID.randomUUID();
        tx.executeWithoutResult(s -> {
            insertEntry(entry, UUID.randomUUID(), "DISBURSAL");
            insertPosting(entry, "LOAN_RECEIVABLE", "DEBIT", "100.00");
            insertPosting(entry, "BANK_SETTLEMENT", "CREDIT", "95.28");
            insertPosting(entry, "FEE_INCOME", "CREDIT", "4.72");
        });
        assertEquals(3, postingCount(entry));
    }

    @Test
    void unbalancedEntryIsRolledBack() {
        UUID entry = UUID.randomUUID();
        assertRejected("not balanced", () -> tx.executeWithoutResult(s -> {
            insertEntry(entry, UUID.randomUUID(), "MAIN");
            insertPosting(entry, "BANK_SETTLEMENT", "DEBIT", "100.00");
            insertPosting(entry, "ADJUSTMENTS", "CREDIT", "99.99");
        }));
        assertEquals(0, entryCount(entry));
        assertEquals(0, postingCount(entry));
    }

    @Test
    void oneSidedEntryIsRejected() {
        UUID entry = UUID.randomUUID();
        assertRejected("not balanced", () -> tx.executeWithoutResult(s -> {
            insertEntry(entry, UUID.randomUUID(), "MAIN");
            insertPosting(entry, "BANK_SETTLEMENT", "DEBIT", "100.00");
        }));
    }

    @Test
    void entryWithoutPostingsIsRejected() {
        UUID entry = UUID.randomUUID();
        assertRejected("not balanced", () -> insertEntry(entry, UUID.randomUUID(), "MAIN"));
        assertEquals(0, entryCount(entry));
    }

    // ---------- append-only ----------

    @ParameterizedTest
    @ValueSource(strings = {
            "update postings set amount = amount + 1 where journal_entry_id = ?",
            "delete from postings where journal_entry_id = ?",
            "update journal_entries set description = 'edited' where id = ?",
            "delete from journal_entries where id = ?"})
    void historyCannotBeEdited(String sql) {
        UUID entry = balancedEntry();
        assertRejected("append-only", () -> jdbc.update(sql, entry));
        assertEquals(1, entryCount(entry));
        assertEquals(2, postingCount(entry));
    }

    @ParameterizedTest
    @ValueSource(strings = {"truncate postings", "truncate journal_entries cascade"})
    void historyCannotBeTruncated(String sql) {
        balancedEntry();
        assertRejected("append-only", () -> jdbc.execute(sql));
    }

    @Test @DisplayName("even a balanced pair of postings cannot be added to a committed entry")
    void committedEntryIsClosed() {
        UUID entry = balancedEntry();
        assertRejected("already committed", () -> tx.executeWithoutResult(s -> {
            insertPosting(entry, "BANK_SETTLEMENT", "DEBIT", "1.00");
            insertPosting(entry, "ADJUSTMENTS", "CREDIT", "1.00");
        }));
        assertEquals(2, postingCount(entry));
    }

    // ---------- exactly-once ----------

    @Test
    void sameSourceAndPurposePostsOnlyOnce() {
        UUID source = UUID.randomUUID();
        entryFor(source, "MAIN");
        assertRejected("uq_journal_source", () -> entryFor(source, "MAIN"));
        entryFor(source, "REVERSAL"); // another movement of the same operation is fine
        assertEquals(2, jdbc.queryForObject(
                "select count(*) from journal_entries where source_id = ?", Integer.class, source));
    }

    // ---------- column rules ----------

    @ParameterizedTest
    @ValueSource(strings = {"0.00", "-5.00"})
    void postingAmountMustBePositive(String amount) {
        assertRejected("ck_posting_amount", () -> tx.executeWithoutResult(s -> {
            UUID entry = UUID.randomUUID();
            insertEntry(entry, UUID.randomUUID(), "MAIN");
            insertPosting(entry, "BANK_SETTLEMENT", "DEBIT", amount);
        }));
    }

    @Test
    void postingDirectionMustBeDebitOrCredit() {
        assertRejected("ck_posting_direction", () -> tx.executeWithoutResult(s -> {
            UUID entry = UUID.randomUUID();
            insertEntry(entry, UUID.randomUUID(), "MAIN");
            insertPosting(entry, "BANK_SETTLEMENT", "IN", "1.00");
        }));
    }

    @Test
    void accountBelongsToExactlyOneOwner() throws Exception {
        UUID wallet = newWallet();
        assertRejected("ck_account_owner",
                () -> jdbc.update("insert into accounts (type) values ('LIABILITY')"));
        assertRejected("ck_account_owner", () -> jdbc.update(
                "insert into accounts (code, wallet_id, type) values ('BOTH', ?, 'LIABILITY')", wallet));
    }

    @Test
    void walletHasOneLiabilityAccount() throws Exception {
        UUID wallet = newWallet();
        assertRejected("ck_wallet_account_liability",
                () -> jdbc.update("insert into accounts (wallet_id, type) values (?, 'ASSET')", wallet));
        jdbc.update("insert into accounts (wallet_id, type) values (?, 'LIABILITY')", wallet);
        assertRejected("uq_account_wallet",
                () -> jdbc.update("insert into accounts (wallet_id, type) values (?, 'LIABILITY')", wallet));
    }

    // ---------- helpers ----------

    private UUID balancedEntry() {
        return entryFor(UUID.randomUUID(), "MAIN");
    }

    private UUID entryFor(UUID source, String purpose) {
        UUID entry = UUID.randomUUID();
        tx.executeWithoutResult(s -> {
            insertEntry(entry, source, purpose);
            insertPosting(entry, "BANK_SETTLEMENT", "DEBIT", "100.00");
            insertPosting(entry, "ADJUSTMENTS", "CREDIT", "100.00");
        });
        return entry;
    }

    private void insertEntry(UUID id, UUID source, String purpose) {
        jdbc.update("insert into journal_entries (id, source_type, source_id, purpose) values (?, 'TEST', ?, ?)",
                id, source, purpose);
    }

    private void insertPosting(UUID entry, String account, String direction, String amount) {
        jdbc.update("insert into postings (id, journal_entry_id, account_id, direction, amount) "
                        + "values (?, ?, (select id from accounts where code = ?), ?, ?)",
                UUID.randomUUID(), entry, account, direction, new BigDecimal(amount));
    }

    private int entryCount(UUID entry) {
        return jdbc.queryForObject("select count(*) from journal_entries where id = ?", Integer.class, entry);
    }

    private int postingCount(UUID entry) {
        return jdbc.queryForObject("select count(*) from postings where journal_entry_id = ?", Integer.class, entry);
    }

    /** The message check makes sure the intended rule fired, not some other failure. */
    private static void assertRejected(String expected, Runnable action) {
        Exception e = assertThrows(Exception.class, action::run);
        StringBuilder messages = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) messages.append(t.getMessage()).append('\n');
        assertTrue(messages.toString().contains(expected), () -> "expected '" + expected + "' in: " + messages);
    }
}
