package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.domain.RequestLogCursor;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.SessionSummary;
import com.aether.gateway.core.domain.UsageAggregate;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.core.port.RequestLogQueryPort;
import com.aether.gateway.core.port.SessionQueryPort;
import com.aether.gateway.core.port.TierSavingsQueryPort;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger;
import com.aether.gateway.core.port.UsageQueryPort;
import com.aether.gateway.observability.QueuedRequestLog;
import com.aether.gateway.observability.RequestLogBatchStore;
import com.aether.gateway.observability.UsageAggregator;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.util.Optional;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The request log of lite mode with a data directory: the most recent
 * {@code capacity} rows in SQLite. {@link #log} writes in the caller's
 * thread; the gateway logs through a {@link QueuedRequestLog} that writes
 * here in batches, so that no request waits for the file.
 */
public class SqliteRequestLog implements RequestLogBatchStore, RequestLogPort, RequestLogQueryPort, UsageQueryPort, SessionQueryPort, TierSavingsQueryPort,
        com.aether.gateway.core.port.AbArmStatsQueryPort {

    private static final String CHAIN_SEPARATOR = "\u001F";
    private static final String COLUMNS = """
            id, api_key_id, trace_id, route_alias, provider, model, prompt_id, prompt_version, streamed, cache_outcome,
            similarity, input_tokens, output_tokens, cost_usd, saved_usd, ttfb_ms, total_ms, attempt_count,
            failover_chain, status, error_code, created_at, session_id, tool_calls, tier, tier_classified, ab_arm, customer_id, feature_id, tier_savings_usd,
            tool_result_flags, linked_request_id""";

    /** SQLITE_BUSY, LOCKED, READONLY, IOERR, FULL and CANTOPEN: the file, not the row. */
    private static final Set<Integer> UNAVAILABLE = Set.of(5, 6, 8, 10, 13, 14);

    private final SqliteDatabase database;
    private final int capacity;

    public SqliteRequestLog(SqliteDatabase database, int capacity) {
        this.database = database;
        this.capacity = capacity;
    }

    @Override
    public void log(RequestLogEntry entry) {
        write(List.of(entry));
    }

    @Override
    public void write(List<RequestLogEntry> rows) {
        database.write(c -> {
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO request_log (" + COLUMNS + ", created_at_nanos) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                for (RequestLogEntry row : rows) {
                    bind(insert, row);
                    insert.executeUpdate();
                }
            }
            try (PreparedStatement prune = c.prepareStatement(
                    "DELETE FROM request_log WHERE sequence <= (SELECT max(sequence) FROM request_log) - ?")) {
                prune.setInt(1, capacity);
                prune.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public boolean isUnavailable(Throwable failure) {
        return Stream.iterate(failure, Objects::nonNull, Throwable::getCause)
                .anyMatch(cause -> cause instanceof SQLException e && UNAVAILABLE.contains(e.getErrorCode() & 0xff));
    }

    @Override
    public List<RequestLogEntry> olderThan(RequestLogCursor cursor, int limit) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT " + COLUMNS
                    + " FROM request_log WHERE created_at_nanos < ? OR (created_at_nanos = ? AND id < ?) ORDER BY created_at_nanos DESC, id DESC LIMIT ?")) {
                select.setLong(1, nanosOf(cursor.createdAt()));
                select.setLong(2, nanosOf(cursor.createdAt()));
                select.setString(3, cursor.id().toString());
                select.setInt(4, limit);
                return entries(select);
            }
        });
    }

    @Override
    public List<RequestLogEntry> recent(int limit) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM request_log ORDER BY created_at_nanos DESC, id DESC LIMIT ?")) {
                select.setInt(1, limit);
                return entries(select);
            }
        });
    }

    @Override
    public List<UsageAggregate> query(Instant from, Instant to, String groupBy, Optional<UUID> apiKeyId) {
        List<RequestLogEntry> window = database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM request_log WHERE created_at_nanos >= ? AND created_at_nanos < ?")) {
                select.setLong(1, nanosOf(from));
                select.setLong(2, nanosOf(to));
                return entries(select);
            }
        });
        return UsageAggregator.aggregate(window, from, to, groupBy, apiKeyId);
    }

    @Override
    public List<com.aether.gateway.core.domain.experiment.ArmStats> abArmStats() {
        return com.aether.gateway.core.domain.experiment.ArmStats.totalsOf(database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT " + COLUMNS + " FROM request_log WHERE ab_arm IS NOT NULL")) {
                return entries(select);
            }
        }));
    }

    @Override
    public List<TierSavingsLedger.RouteSavings> tierSavingsByRoute() {
        return TierSavingsLedger.totalsOf(database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM request_log WHERE tier IS NOT NULL AND tier_savings_usd IS NOT NULL")) {
                return entries(select);
            }
        }));
    }

    @Override
    public List<SessionSummary> sessions(UUID apiKeyId, int limit) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("""
                    SELECT session_id, count(*) AS turns,
                           coalesce(sum(input_tokens), 0) AS input_tokens, coalesce(sum(output_tokens), 0) AS output_tokens,
                           min(created_at_nanos) AS first_nanos, max(created_at_nanos) AS last_nanos
                    FROM request_log WHERE api_key_id = ? AND session_id IS NOT NULL
                    GROUP BY session_id ORDER BY last_nanos DESC LIMIT ?""")) {
                select.setString(1, apiKeyId.toString());
                select.setInt(2, limit);
                List<SessionSummary> rows = new ArrayList<>();
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        String sessionId = rs.getString("session_id");
                        rows.add(new SessionSummary(
                                sessionId,
                                rs.getInt("turns"),
                                rs.getLong("input_tokens"),
                                rs.getLong("output_tokens"),
                                sessionCost(c, apiKeyId, sessionId),
                                instantOf(rs.getLong("first_nanos")),
                                instantOf(rs.getLong("last_nanos"))));
                    }
                }
                return List.copyOf(rows);
            }
        });
    }

    @Override
    public List<RequestLogEntry> timeline(UUID apiKeyId, String sessionId) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM request_log WHERE api_key_id = ? AND session_id = ? ORDER BY created_at_nanos, sequence")) {
                select.setString(1, apiKeyId.toString());
                select.setString(2, sessionId);
                return entries(select);
            }
        });
    }

    private static BigDecimal sessionCost(Connection c, UUID apiKeyId, String sessionId) throws SQLException {
        try (PreparedStatement select = c.prepareStatement(
                "SELECT cost_usd FROM request_log WHERE api_key_id = ? AND session_id = ? AND cost_usd IS NOT NULL")) {
            select.setString(1, apiKeyId.toString());
            select.setString(2, sessionId);
            BigDecimal total = BigDecimal.ZERO;
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    total = total.add(new BigDecimal(rs.getString(1)));
                }
            }
            return total;
        }
    }

    private static Instant instantOf(long nanos) {
        return Instant.ofEpochSecond(Math.floorDiv(nanos, 1_000_000_000L), Math.floorMod(nanos, 1_000_000_000L));
    }

    private static void bind(PreparedStatement s, RequestLogEntry e) throws SQLException {
        setText(s, 1, e.id().toString());
        setText(s, 2, text(e.apiKeyId()));
        setText(s, 3, e.traceId());
        setText(s, 4, e.routeAlias());
        setText(s, 5, e.provider());
        setText(s, 6, e.model());
        setText(s, 7, text(e.promptId()));
        setInt(s, 8, e.promptVersion());
        s.setInt(9, e.streamed() ? 1 : 0);
        setText(s, 10, e.cacheOutcome());
        if (e.similarity() == null) {
            s.setNull(11, Types.REAL);
        } else {
            s.setDouble(11, e.similarity());
        }
        setInt(s, 12, e.inputTokens());
        setInt(s, 13, e.outputTokens());
        setText(s, 14, text(e.costUsd()));
        setText(s, 15, text(e.savedUsd()));
        setInt(s, 16, e.ttfbMs());
        setInt(s, 17, e.totalMs());
        setInt(s, 18, e.attemptCount());
        setText(s, 19, String.join(CHAIN_SEPARATOR, e.failoverChain()));
        setText(s, 20, e.status());
        setText(s, 21, e.errorCode());
        setText(s, 22, e.createdAt().toString());
        setText(s, 23, e.sessionId());
        setText(s, 24, String.join(CHAIN_SEPARATOR, e.toolCalls()));
        setText(s, 25, e.tier());
        setText(s, 26, e.tierClassified());
        setText(s, 27, e.abArm());
        setText(s, 28, e.customerId());
        setText(s, 29, e.featureId());
        setText(s, 30, text(e.tierSavingsUsd()));
        setText(s, 31, String.join(CHAIN_SEPARATOR, e.toolResultFlags()));
        setText(s, 32, text(e.linkedRequestId()));
        s.setLong(33, nanosOf(e.createdAt()));
    }

    /** Without the one character that Postgres does not take, so that a row reads the same from either. */
    private static void setText(PreparedStatement s, int index, String value) throws SQLException {
        s.setString(index, value == null ? null : value.replace("\u0000", ""));
    }

    private static List<RequestLogEntry> entries(PreparedStatement select) throws SQLException {
        List<RequestLogEntry> rows = new ArrayList<>();
        try (ResultSet rs = select.executeQuery()) {
            while (rs.next()) {
                rows.add(entryOf(rs));
            }
        }
        return List.copyOf(rows);
    }

    private static RequestLogEntry entryOf(ResultSet rs) throws SQLException {
        return new RequestLogEntry(
                UUID.fromString(rs.getString("id")),
                parsed(rs.getString("api_key_id"), UUID::fromString),
                rs.getString("trace_id"),
                rs.getString("route_alias"),
                rs.getString("provider"),
                rs.getString("model"),
                parsed(rs.getString("prompt_id"), UUID::fromString),
                nullableInt(rs, "prompt_version"),
                rs.getInt("streamed") == 1,
                rs.getString("cache_outcome"),
                nullableDouble(rs),
                nullableInt(rs, "input_tokens"),
                nullableInt(rs, "output_tokens"),
                parsed(rs.getString("cost_usd"), BigDecimal::new),
                parsed(rs.getString("saved_usd"), BigDecimal::new),
                nullableInt(rs, "ttfb_ms"),
                nullableInt(rs, "total_ms"),
                nullableInt(rs, "attempt_count"),
                chainOf(rs.getString("failover_chain")),
                rs.getString("status"),
                rs.getString("error_code"),
                Instant.parse(rs.getString("created_at")),
                rs.getString("session_id"),
                chainOf(rs.getString("tool_calls")),
                rs.getString("tier"),
                rs.getString("tier_classified"),
                rs.getString("ab_arm"),
                rs.getString("customer_id"),
                rs.getString("feature_id"),
                parsed(rs.getString("tier_savings_usd"), BigDecimal::new),
                chainOf(rs.getString("tool_result_flags")),
                parsed(rs.getString("linked_request_id"), UUID::fromString));
    }

    private static List<String> chainOf(String stored) {
        return stored.isEmpty() ? List.of() : Arrays.asList(stored.split(CHAIN_SEPARATOR, -1));
    }

    private static long nanosOf(Instant instant) {
        return instant.getEpochSecond() * 1_000_000_000L + instant.getNano();
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static <T> T parsed(String value, Function<String, T> parser) {
        return value == null ? null : parser.apply(value);
    }

    private static void setInt(PreparedStatement s, int index, Integer value) throws SQLException {
        if (value == null) {
            s.setNull(index, Types.INTEGER);
        } else {
            s.setInt(index, value);
        }
    }

    private static Integer nullableInt(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static Double nullableDouble(ResultSet rs) throws SQLException {
        double value = rs.getDouble("similarity");
        return rs.wasNull() ? null : value;
    }
}
