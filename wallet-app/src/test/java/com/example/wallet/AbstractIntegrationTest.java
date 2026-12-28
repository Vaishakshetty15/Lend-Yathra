package com.example.wallet;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One real Postgres for the whole test run (singleton container: started once, reaped by Testcontainers).
 * Tests isolate themselves by creating fresh wallets with random ids, so no cleanup is needed.
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class AbstractIntegrationTest {

    static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:16-alpine");

    static { PG.start(); }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", PG::getJdbcUrl);
        r.add("spring.datasource.username", PG::getUsername);
        r.add("spring.datasource.password", PG::getPassword);
    }

    protected static final MediaType JSON = MediaType.APPLICATION_JSON;

    @Autowired protected MockMvc mvc;
    @Autowired protected JdbcTemplate jdbc;

    protected static String key() { return UUID.randomUUID().toString(); }

    protected UUID newWallet() throws Exception {
        String body = mvc.perform(post("/wallets").contentType(JSON)
                        .content("{\"userId\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.walletId"));
    }

    protected UUID fundedWallet(String amount) throws Exception {
        UUID w = newWallet();
        credit(w, key(), amount).andExpect(status().isOk());
        return w;
    }

    protected static final String REASON = "test adjustment";

    /** Money in and out of a wallet goes through the admin adjustment endpoint. */
    protected ResultActions credit(UUID wallet, String key, String amount) throws Exception {
        return adjust(wallet, key, "CREDIT", amount);
    }

    protected ResultActions debit(UUID wallet, String key, String amount) throws Exception {
        return adjust(wallet, key, "DEBIT", amount);
    }

    private ResultActions adjust(UUID wallet, String key, String direction, String amount) throws Exception {
        return mvc.perform(post("/admin/wallets/{id}/adjustments", wallet).header("Idempotency-Key", key)
                .contentType(JSON).content("{\"direction\":\"" + direction + "\",\"amount\":" + amount
                        + ",\"reason\":\"" + REASON + "\"}"));
    }

    protected ResultActions transfer(UUID from, UUID to, String key, String amount) throws Exception {
        return mvc.perform(post("/transfers").header("Idempotency-Key", key).contentType(JSON)
                .content("{\"fromWalletId\":\"" + from + "\",\"toWalletId\":\"" + to + "\",\"amount\":" + amount + "}"));
    }

    protected void assertBalance(UUID wallet, double expected) throws Exception {
        mvc.perform(get("/wallets/{id}/balance", wallet))
                .andExpect(status().isOk()).andExpect(jsonPath("$.balance").value(expected));
    }

    protected int ledgerRows(UUID wallet) {
        return jdbc.queryForObject("select count(*) from postings p join accounts a on a.id = p.account_id "
                + "where a.wallet_id = ?", Integer.class, wallet);
    }

    protected static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }
}
