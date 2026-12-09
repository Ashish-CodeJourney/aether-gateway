package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.port.CustomerSpendPort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;

/**
 * Issue #109: lite mode keeps customer spend in memory, so at startup it is
 * rebuilt from the request log, the source of truth: every customer's cost
 * under each key since the start of the current UTC month.
 */
public final class SqliteCustomerSpendHistory {

    private SqliteCustomerSpendHistory() {
    }

    public static void restoreInto(SqliteDatabase database, CustomerSpendPort spend, Clock clock) {
        Instant monthStart = YearMonth.now(clock.withZone(ZoneOffset.UTC)).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        long fromNanos = monthStart.getEpochSecond() * 1_000_000_000L;
        database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("""
                    SELECT api_key_id, customer_id, cost_usd FROM request_log
                    WHERE created_at_nanos >= ? AND customer_id IS NOT NULL AND api_key_id IS NOT NULL AND cost_usd IS NOT NULL""")) {
                select.setLong(1, fromNanos);
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        BigDecimal cost = new BigDecimal(rs.getString("cost_usd"));
                        if (cost.signum() > 0) {
                            spend.charge(rs.getString("api_key_id"), rs.getString("customer_id"), cost);
                        }
                    }
                }
            }
            return null;
        });
    }
}
