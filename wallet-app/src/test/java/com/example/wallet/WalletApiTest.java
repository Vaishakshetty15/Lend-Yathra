package com.example.wallet;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataIntegrityViolationException;

/** End-to-end through HTTP, service and a real Postgres. One test per scenario. */
class WalletApiTest extends AbstractIntegrationTest {

    // ---------- wallet creation ----------

    @Test @DisplayName("create wallet: 201 with 0.00 balance; same user again -> 409 WALLET_ALREADY_EXISTS")
    void createWallet() throws Exception {
        String user = UUID.randomUUID().toString();
        String req = "{\"userId\":\"" + user + "\"}";
        mvc.perform(post("/wallets").contentType(JSON).content(req))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.balance").value(0.0))
                .andExpect(jsonPath("$.walletId").isNotEmpty());
        mvc.perform(post("/wallets").contentType(JSON).content(req))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("WALLET_ALREADY_EXISTS"));
    }

    @Test @DisplayName("create wallet with a missing or malformed userId -> 400")
    void createWalletInvalid() throws Exception {
        mvc.perform(post("/wallets").contentType(JSON).content("{}")).andExpect(status().isBadRequest());
        mvc.perform(post("/wallets").contentType(JSON).content("{\"userId\":\"not-a-uuid\"}")).andExpect(status().isBadRequest());
    }

    // ---------- admin adjustments ----------

    @Test @DisplayName("credit 100.50 then debit 40.00: balance 60.50 and two ledger rows with balanceAfter")
    void creditThenDebit() throws Exception {
        UUID w = newWallet();
        credit(w, key(), "100.50").andExpect(status().isOk())
                .andExpect(jsonPath("$.direction").value("CREDIT")).andExpect(jsonPath("$.balanceAfter").value(100.5))
                .andExpect(jsonPath("$.reason").value(REASON));
        debit(w, key(), "40.00").andExpect(status().isOk())
                .andExpect(jsonPath("$.direction").value("DEBIT")).andExpect(jsonPath("$.balanceAfter").value(60.5));
        assertBalance(w, 60.5);
        assertEquals(2, ledgerRows(w));
        mvc.perform(get("/wallets/{id}/transactions", w))
                .andExpect(jsonPath("$.content[0].type").value("DEBIT"))
                .andExpect(jsonPath("$.content[0].balanceAfter").value(60.5))
                .andExpect(jsonPath("$.content[0].transferId").isEmpty())
                .andExpect(jsonPath("$.content[1].type").value("CREDIT"));
    }

    @Test @DisplayName("debit more than the balance -> 422 INSUFFICIENT_BALANCE, balance and ledger unchanged")
    void insufficientBalance() throws Exception {
        UUID w = fundedWallet("10.00");
        debit(w, key(), "10.01").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
        assertBalance(w, 10.0);
        assertEquals(1, ledgerRows(w));
    }

    @Test @DisplayName("debit of exactly the balance succeeds and leaves 0.00")
    void debitExactBalance() throws Exception {
        UUID w = fundedWallet("10.00");
        debit(w, key(), "10.00").andExpect(status().isOk());
        assertBalance(w, 0.0);
    }

    @ParameterizedTest(name = "amount body {0} -> 400, no ledger row")
    @ValueSource(strings = {"0", "-5", "1.234", "1.230", "\"abc\"", "null", "100000000000000000.00"})
    @DisplayName("invalid amounts are rejected with 400 and write nothing")
    void invalidAmounts(String amount) throws Exception {
        UUID w = newWallet();
        credit(w, key(), amount).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        assertEquals(0, ledgerRows(w));
    }

    @Test @DisplayName("missing fields, unknown direction, blank or >255 char reason and malformed JSON -> 400")
    void malformedBodies() throws Exception {
        UUID w = newWallet();
        String[] bodies = {"{}", "{amount", "",
                "{\"amount\":1,\"reason\":\"r\"}",
                "{\"direction\":\"CREDIT\",\"reason\":\"r\"}",
                "{\"direction\":\"CREDIT\",\"amount\":1}",
                "{\"direction\":\"IN\",\"amount\":1,\"reason\":\"r\"}",
                "{\"direction\":\"CREDIT\",\"amount\":1,\"reason\":\"  \"}",
                "{\"direction\":\"CREDIT\",\"amount\":1,\"reason\":\"" + "r".repeat(256) + "\"}"};
        for (String body : bodies) {
            mvc.perform(post("/admin/wallets/{id}/adjustments", w).header("Idempotency-Key", key())
                            .contentType(JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, ledgerRows(w));
    }

    @Test @DisplayName("missing, blank or >100 char Idempotency-Key -> 400")
    void badIdempotencyKey() throws Exception {
        UUID w = newWallet();
        mvc.perform(post("/admin/wallets/{id}/adjustments", w).contentType(JSON)
                        .content("{\"direction\":\"CREDIT\",\"amount\":1,\"reason\":\"r\"}"))
                .andExpect(status().isBadRequest());
        credit(w, " ", "1").andExpect(status().isBadRequest());
        credit(w, "k".repeat(101), "1").andExpect(status().isBadRequest());
        assertEquals(0, ledgerRows(w));
    }

    @Test @DisplayName("the old customer credit and debit endpoints are gone")
    void customerCreditDebitRemoved() throws Exception {
        UUID w = newWallet();
        for (String path : new String[]{"/wallets/{id}/credit", "/wallets/{id}/debit"}) {
            mvc.perform(post(path, w).header("Idempotency-Key", key()).contentType(JSON).content("{\"amount\":1}"))
                    .andExpect(status().isNotFound());
        }
        assertBalance(w, 0.0);
    }

    @Test @DisplayName("unknown wallet -> 404 on balance, adjustments and transactions; bad UUID -> 400")
    void unknownWallet() throws Exception {
        UUID ghost = UUID.randomUUID();
        mvc.perform(get("/wallets/{id}/balance", ghost)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("WALLET_NOT_FOUND"));
        credit(ghost, key(), "1").andExpect(status().isNotFound());
        debit(ghost, key(), "1").andExpect(status().isNotFound());
        mvc.perform(get("/wallets/{id}/transactions", ghost)).andExpect(status().isNotFound());
        mvc.perform(get("/wallets/not-a-uuid/balance")).andExpect(status().isBadRequest());
    }

    // ---------- transfers ----------

    @Test @DisplayName("transfer: both balances move, one journal entry debits the sender and credits the receiver")
    void transferHappyPath() throws Exception {
        UUID a = fundedWallet("100.00");
        UUID b = newWallet();
        String resp = body(transfer(a, b, key(), "30.25").andExpect(status().isOk())
                .andExpect(jsonPath("$.fromWalletId").value(a.toString()))
                .andExpect(jsonPath("$.toWalletId").value(b.toString())));
        UUID transferId = UUID.fromString(JsonPath.read(resp, "$.transferId"));

        assertBalance(a, 69.75);
        assertBalance(b, 30.25);
        String postingSql = """
                select a.wallet_id from postings p
                join accounts a on a.id = p.account_id
                join journal_entries e on e.id = p.journal_entry_id
                where e.source_type = 'TRANSFER' and e.source_id = ? and p.direction = ?""";
        assertEquals(a, jdbc.queryForObject(postingSql, UUID.class, transferId, "DEBIT"));
        assertEquals(b, jdbc.queryForObject(postingSql, UUID.class, transferId, "CREDIT"));
    }

    @Test @DisplayName("transfer with insufficient funds -> 422, neither wallet changes, no ledger rows")
    void transferInsufficient() throws Exception {
        UUID a = fundedWallet("10.00");
        UUID b = fundedWallet("5.00");
        transfer(a, b, key(), "10.01").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_BALANCE"));
        assertBalance(a, 10.0);
        assertBalance(b, 5.0);
        assertEquals(1, ledgerRows(a));
        assertEquals(1, ledgerRows(b));
    }

    @Test @DisplayName("transfer to the same wallet -> 400")
    void selfTransfer() throws Exception {
        UUID a = fundedWallet("10.00");
        transfer(a, a, key(), "1").andExpect(status().isBadRequest());
        assertBalance(a, 10.0);
    }

    @Test @DisplayName("transfer to an unknown wallet -> 404 and the sender is NOT debited (rollback)")
    void transferToUnknown() throws Exception {
        UUID a = fundedWallet("10.00");
        transfer(a, UUID.randomUUID(), key(), "1").andExpect(status().isNotFound());
        transfer(UUID.randomUUID(), a, key(), "1").andExpect(status().isNotFound());
        assertBalance(a, 10.0);
        assertEquals(1, ledgerRows(a));
    }

    // ---------- idempotency ----------

    @Test @DisplayName("credit replay: same key twice -> identical response, credited once, one ledger row")
    void creditReplay() throws Exception {
        UUID w = newWallet();
        String k = key();
        String first = body(credit(w, k, "100.50").andExpect(status().isOk()));
        String second = body(credit(w, k, "100.5").andExpect(status().isOk())); // 100.5 == 100.50
        assertEquals(first, second);
        assertBalance(w, 100.5);
        assertEquals(1, ledgerRows(w));
    }

    @Test @DisplayName("same key with a different amount -> 409 IDEMPOTENCY_CONFLICT, nothing applied")
    void keyReuseDifferentAmount() throws Exception {
        UUID w = newWallet();
        String k = key();
        credit(w, k, "100.50").andExpect(status().isOk());
        credit(w, k, "5.00").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_CONFLICT"));
        debit(w, k, "100.50").andExpect(status().isConflict()); // different direction, same key
        mvc.perform(post("/admin/wallets/{id}/adjustments", w).header("Idempotency-Key", k).contentType(JSON)
                        .content("{\"direction\":\"CREDIT\",\"amount\":100.50,\"reason\":\"another\"}"))
                .andExpect(status().isConflict());
        assertBalance(w, 100.5);
        assertEquals(1, ledgerRows(w));
    }

    @Test @DisplayName("debit replay after the balance hit 0 returns the original 200, not a new 422")
    void debitReplayAfterBalanceDropped() throws Exception {
        UUID w = fundedWallet("100.00");
        String k = key();
        String first = body(debit(w, k, "100.00").andExpect(status().isOk()));
        String replay = body(debit(w, k, "100.00").andExpect(status().isOk()));
        assertEquals(first, replay);
        assertBalance(w, 0.0);
        assertEquals(2, ledgerRows(w));
    }

    @Test @DisplayName("transfer replay: same transferId returned, money moved once")
    void transferReplay() throws Exception {
        UUID a = fundedWallet("100.00");
        UUID b = newWallet();
        String k = key();
        String first = body(transfer(a, b, k, "10.00").andExpect(status().isOk()));
        String replay = body(transfer(a, b, k, "10.00").andExpect(status().isOk()));
        assertEquals(first, replay);
        assertBalance(a, 90.0);
        assertBalance(b, 10.0);
        transfer(a, fundedWallet("1.00"), k, "10.00").andExpect(status().isConflict()); // same key, other target
    }

    @Test @DisplayName("idempotency keys are scoped per wallet: same key on two wallets is independent")
    void keyScopedPerWallet() throws Exception {
        UUID w1 = newWallet();
        UUID w2 = newWallet();
        String k = key();
        credit(w1, k, "10.00").andExpect(status().isOk());
        credit(w2, k, "20.00").andExpect(status().isOk());
        assertBalance(w1, 10.0);
        assertBalance(w2, 20.0);
    }

    // ---------- history ----------

    @Test @DisplayName("transactions: newest first, paginated; page sizes outside 1..100 -> 400")
    void pagination() throws Exception {
        UUID w = newWallet();
        for (int i = 1; i <= 5; i++) credit(w, key(), String.valueOf(i)).andExpect(status().isOk());

        mvc.perform(get("/wallets/{id}/transactions?page=0&size=2", w)).andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(5)).andExpect(jsonPath("$.totalPages").value(3))
                .andExpect(jsonPath("$.content[0].amount").value(5.0)).andExpect(jsonPath("$.content[1].amount").value(4.0));
        mvc.perform(get("/wallets/{id}/transactions?page=2&size=2", w)).andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1)).andExpect(jsonPath("$.content[0].amount").value(1.0));
        mvc.perform(get("/wallets/{id}/transactions?size=0", w)).andExpect(status().isBadRequest());
        mvc.perform(get("/wallets/{id}/transactions?size=101", w)).andExpect(status().isBadRequest());
        mvc.perform(get("/wallets/{id}/transactions?page=-1", w)).andExpect(status().isBadRequest());
    }

    @Test @DisplayName("a transfer shows up in both wallets' histories with the right type and counterparty")
    void transferInHistory() throws Exception {
        UUID a = fundedWallet("50.00");
        UUID b = newWallet();
        transfer(a, b, key(), "20.00").andExpect(status().isOk());
        mvc.perform(get("/wallets/{id}/transactions", a)).andExpect(jsonPath("$.content[0].type").value("TRANSFER_OUT"))
                .andExpect(jsonPath("$.content[0].counterpartyWalletId").value(b.toString()));
        mvc.perform(get("/wallets/{id}/transactions", b)).andExpect(jsonPath("$.content[0].type").value("TRANSFER_IN"))
                .andExpect(jsonPath("$.content[0].counterpartyWalletId").value(a.toString()));
    }

    // ---------- database as the last line of defence ----------

    @Test @DisplayName("DB CHECK rejects a negative balance even if application code were wrong")
    void dbRejectsNegativeBalance() throws Exception {
        UUID w = newWallet();
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update wallets set balance = -1 where id = ?", w));
    }

    @Test @DisplayName("DB UNIQUE constraints reject a duplicate key even without the lock")
    void dbRejectsDuplicateKey() throws Exception {
        UUID w = newWallet();
        UUID other = newWallet();
        String transferSql = "insert into transfers(id, from_wallet_id, to_wallet_id, amount, idempotency_key, created_at)"
                + " values (?, ?, ?, 1, 'dup', now())";
        jdbc.update(transferSql, UUID.randomUUID(), w, other);
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update(transferSql, UUID.randomUUID(), w, other));

        String adjustmentSql = "insert into adjustments(id, wallet_id, direction, amount, reason, idempotency_key,"
                + " created_at) values (?, ?, 'CREDIT', 1, 'r', 'dup', now())";
        jdbc.update(adjustmentSql, UUID.randomUUID(), w);
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update(adjustmentSql, UUID.randomUUID(), w));
    }

    @Test @DisplayName("every error has the {code, message, timestamp} shape; unknown route keeps its 404")
    void errorShape() throws Exception {
        mvc.perform(get("/nope")).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("HTTP_404"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }
}
