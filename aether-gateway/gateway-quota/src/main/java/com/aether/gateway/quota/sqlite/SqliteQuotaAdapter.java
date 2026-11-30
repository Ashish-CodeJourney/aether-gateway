package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.SoftLimitCalculator;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.quota.inmemory.InMemoryQuotaAdapter;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.YearMonth;
import java.time.ZoneOffset;

public class SqliteQuotaAdapter implements QuotaPort {

    private static final Duration RESERVATION_TTL = Duration.ofMinutes(5);

    private final SqliteDatabase database;
    private final InstantSource clock;
    private final InMemoryQuotaAdapter rateAndConcurrency;

    public SqliteQuotaAdapter(SqliteDatabase database, InstantSource clock) {
        this.database = database;
        this.clock = clock;
        this.rateAndConcurrency = new InMemoryQuotaAdapter(clock);
    }

    @Override
    public QuotaDecision checkAndReserve(ApiKeyContext key, String requestId, long estimatedTokens) {
        var unbudgeted = new ApiKeyContext(key.keyId(), key.rpsLimit(), key.concurrencyLimit(), null);
        QuotaDecision admission = rateAndConcurrency.checkAndReserve(unbudgeted, requestId, estimatedTokens);
        if (key.monthlyTokenBudget() == null) {
            return admission;
        }
        if (admission instanceof QuotaDecision.Rejected rejected) {
            return new QuotaDecision.Rejected(rejected.reason(), remaining(key));
        }
        QuotaDecision decision = database.write(c -> reserve(c, key, requestId, estimatedTokens, clock.instant()));
        if (decision instanceof QuotaDecision.Rejected) {
            rateAndConcurrency.releaseConcurrencySlot(key.keyId(), requestId);
        }
        return decision;
    }

    private static QuotaDecision reserve(Connection c, ApiKeyContext key, String requestId, long estimatedTokens, Instant now)
            throws SQLException {
        long budget = key.monthlyTokenBudget();
        String month = monthOf(now);
        forgetExpiredReservations(c, key.keyId(), now);
        long used = usedThisMonth(c, key.keyId(), month);
        if (used + estimatedTokens > budget) {
            return new QuotaDecision.Rejected("budget_exceeded", Math.max(0, budget - used));
        }
        charge(c, key.keyId(), month, estimatedTokens);
        try (PreparedStatement insert = c.prepareStatement(
                "INSERT OR REPLACE INTO quota_reservation (key_id, request_id, tokens, expires_at) VALUES (?, ?, ?, ?)")) {
            insert.setString(1, key.keyId());
            insert.setString(2, requestId);
            insert.setLong(3, estimatedTokens);
            insert.setLong(4, now.plus(RESERVATION_TTL).toEpochMilli());
            insert.executeUpdate();
        }
        long remaining = Math.max(0, budget - used - estimatedTokens);
        return new QuotaDecision.Allowed(requestId, remaining, SoftLimitCalculator.isNearMonthlyLimit(remaining, budget));
    }

    @Override
    public void reconcile(String keyId, String requestId, long actualTokens) {
        Instant now = clock.instant();
        database.write(c -> {
            forgetExpiredReservations(c, keyId, now);
            long reserved = reservedTokens(c, keyId, requestId);
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM quota_reservation WHERE key_id = ? AND request_id = ?")) {
                delete.setString(1, keyId);
                delete.setString(2, requestId);
                delete.executeUpdate();
            }
            charge(c, keyId, monthOf(now), actualTokens - reserved);
            return null;
        });
    }

    @Override
    public void releaseConcurrencySlot(String keyId, String requestId) {
        rateAndConcurrency.releaseConcurrencySlot(keyId, requestId);
    }

    private long remaining(ApiKeyContext key) {
        Instant now = clock.instant();
        long used = database.read(c -> usedThisMonth(c, key.keyId(), monthOf(now)));
        return Math.max(0, key.monthlyTokenBudget() - used);
    }

    private static void forgetExpiredReservations(Connection c, String keyId, Instant now) throws SQLException {
        try (PreparedStatement delete = c.prepareStatement("DELETE FROM quota_reservation WHERE key_id = ? AND expires_at <= ?")) {
            delete.setString(1, keyId);
            delete.setLong(2, now.toEpochMilli());
            delete.executeUpdate();
        }
    }

    private static long reservedTokens(Connection c, String keyId, String requestId) throws SQLException {
        try (PreparedStatement select = c.prepareStatement(
                "SELECT tokens FROM quota_reservation WHERE key_id = ? AND request_id = ?")) {
            select.setString(1, keyId);
            select.setString(2, requestId);
            try (ResultSet rs = select.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    private static long usedThisMonth(Connection c, String keyId, String month) throws SQLException {
        try (PreparedStatement select = c.prepareStatement("SELECT used FROM quota_usage WHERE key_id = ? AND month = ?")) {
            select.setString(1, keyId);
            select.setString(2, month);
            try (ResultSet rs = select.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    private static void charge(Connection c, String keyId, String month, long tokens) throws SQLException {
        try (PreparedStatement upsert = c.prepareStatement("""
                INSERT INTO quota_usage (key_id, month, used) VALUES (?, ?, ?)
                ON CONFLICT (key_id, month) DO UPDATE SET used = used + excluded.used
                """)) {
            upsert.setString(1, keyId);
            upsert.setString(2, month);
            upsert.setLong(3, tokens);
            upsert.executeUpdate();
        }
    }

    private static String monthOf(Instant instant) {
        return YearMonth.from(instant.atZone(ZoneOffset.UTC)).toString();
    }
}
