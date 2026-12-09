package com.aether.gateway.quota.sqlite;

import com.aether.gateway.quota.inmemory.InMemoryCustomerSpend;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteCustomerSpendHistoryTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T10:00:00Z"), ZoneOffset.UTC);
    private static final String KEY = "6a2f4c1e-0000-4000-8000-000000000109";

    private static void logged(SqliteDatabase db, String keyId, String customerId, String costUsd, String createdAt) {
        db.write(c -> {
            try (PreparedStatement insert = c.prepareStatement("""
                    INSERT INTO request_log (id, api_key_id, streamed, failover_chain, cost_usd, created_at, created_at_nanos, customer_id)
                    VALUES (?, ?, 0, '[]', ?, ?, ?, ?)""")) {
                Instant at = Instant.parse(createdAt);
                insert.setString(1, UUID.randomUUID().toString());
                insert.setString(2, keyId);
                insert.setString(3, costUsd);
                insert.setString(4, createdAt);
                insert.setLong(5, at.getEpochSecond() * 1_000_000_000L + at.getNano());
                insert.setString(6, customerId);
                insert.executeUpdate();
            }
            return null;
        });
    }

    @Test
    void restoresEachCustomersSpendForTheCurrentUtcMonthFromTheRequestLog(@TempDir Path dataDir) {
        try (SqliteDatabase db = LiteSchema.open(dataDir)) {
            logged(db, KEY, "acme", "0.75", "2026-12-01T00:00:00Z");
            logged(db, KEY, "acme", "0.25", "2026-12-08T12:00:00Z");
            logged(db, KEY, "acme", "9.00", "2026-11-30T23:59:59Z");
            logged(db, KEY, "globex", "2.00", "2026-12-05T00:00:00Z");
            logged(db, KEY, null, "5.00", "2026-12-05T00:00:00Z");
            logged(db, KEY, "initech", null, "2026-12-05T00:00:00Z");

            InMemoryCustomerSpend spend = new InMemoryCustomerSpend(CLOCK);
            SqliteCustomerSpendHistory.restoreInto(db, spend, CLOCK);

            assertThat(spend.spentThisMonth(KEY, "acme")).isEqualByComparingTo("1.00");
            assertThat(spend.spentThisMonth(KEY, "globex")).isEqualByComparingTo("2.00");
            assertThat(spend.spentThisMonth(KEY, "initech")).isEqualByComparingTo("0");
            assertThat(spend.reserve(KEY, "acme", "probe", BigDecimal.ONE, BigDecimal.ZERO)).isFalse();
        }
    }
}
