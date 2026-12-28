package com.example.wallet;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** V3 on a database that already holds money, which the other tests (empty database) never exercise. */
class OpeningBalanceMigrationTest extends AbstractIntegrationTest {

    @Test @DisplayName("V3 gives every funded wallet a balanced opening entry equal to its balance")
    void existingBalancesAreCarriedOver() throws SQLException {
        jdbc.execute("create database opening_balance_test");
        String url = PG.getJdbcUrl().replace("/" + PG.getDatabaseName(), "/opening_balance_test");

        migrate(url, "2");
        try (Connection c = DriverManager.getConnection(url, PG.getUsername(), PG.getPassword());
             Statement s = c.createStatement()) {
            s.execute("""
                    insert into wallets (id, user_id, balance, created_at, updated_at) values
                      (gen_random_uuid(), gen_random_uuid(), 150.25, now(), now()),
                      (gen_random_uuid(), gen_random_uuid(), 0.01, now(), now()),
                      (gen_random_uuid(), gen_random_uuid(), 0, now(), now())""");

            migrate(url, "latest");

            // one entry per funded wallet, none for the empty one
            assertEquals(2, number(s, "select count(*) from journal_entries where source_type = 'OPENING_BALANCE'")
                    .intValue());
            assertEquals(2, number(s, "select count(*) from accounts where wallet_id is not null").intValue());
            assertEquals(0, number(s, """
                    select count(*) from wallets w where w.balance <>
                      (select coalesce(sum(case when p.direction = 'CREDIT' then p.amount else -p.amount end), 0)
                       from postings p join accounts a on a.id = p.account_id where a.wallet_id = w.id)""").intValue());
            assertEquals(new BigDecimal("150.26"), number(s, """
                    select sum(p.amount) from postings p join accounts a on a.id = p.account_id
                    where a.code = 'ADJUSTMENTS' and p.direction = 'DEBIT'"""));
            assertEquals(new BigDecimal("150.26"), number(s, "select sum(balance_after) from postings"));
        }
    }

    private static void migrate(String url, String target) {
        Flyway.configure().dataSource(url, PG.getUsername(), PG.getPassword()).target(target).load().migrate();
    }

    private static BigDecimal number(Statement s, String sql) throws SQLException {
        try (ResultSet r = s.executeQuery(sql)) {
            r.next();
            return r.getBigDecimal(1);
        }
    }
}
