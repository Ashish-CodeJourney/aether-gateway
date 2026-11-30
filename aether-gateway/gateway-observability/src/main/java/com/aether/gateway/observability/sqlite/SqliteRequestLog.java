package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.UsageAggregate;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.core.port.RequestLogQueryPort;
import com.aether.gateway.core.port.UsageQueryPort;
import com.aether.gateway.observability.UsageAggregator;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

public class SqliteRequestLog implements RequestLogPort, RequestLogQueryPort, UsageQueryPort {

    private static final String CHAIN_SEPARATOR = "\u001F";
    private static final String COLUMNS = """
            id, api_key_id, trace_id, route_alias, provider, model, prompt_id, prompt_version, streamed, cache_outcome,
            similarity, input_tokens, output_tokens, cost_usd, saved_usd, ttfb_ms, total_ms, attempt_count,
            failover_chain, status, error_code, created_at""";

    private final SqliteDatabase database;
    private final int capacity;

    public SqliteRequestLog(SqliteDatabase database, int capacity) {
        this.database = database;
        this.capacity = capacity;
    }

    @Override
    public void log(RequestLogEntry entry) {
        database.write(c -> {
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO request_log (" + COLUMNS + ", created_at_nanos) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                bind(insert, entry);
                insert.executeUpdate();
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
    public List<RequestLogEntry> recent(int limit) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM request_log ORDER BY created_at_nanos DESC, sequence DESC LIMIT ?")) {
                select.setInt(1, limit);
                return entries(select);
            }
        });
    }

    @Override
    public List<UsageAggregate> query(Instant from, Instant to, String groupBy) {
        List<RequestLogEntry> window = database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT " + COLUMNS + " FROM request_log WHERE created_at_nanos >= ? AND created_at_nanos < ?")) {
                select.setLong(1, nanosOf(from));
                select.setLong(2, nanosOf(to));
                return entries(select);
            }
        });
        return UsageAggregator.aggregate(window, from, to, groupBy);
    }

    private static void bind(PreparedStatement s, RequestLogEntry e) throws SQLException {
        s.setString(1, e.id().toString());
        s.setString(2, text(e.apiKeyId()));
        s.setString(3, e.traceId());
        s.setString(4, e.routeAlias());
        s.setString(5, e.provider());
        s.setString(6, e.model());
        s.setString(7, text(e.promptId()));
        setInt(s, 8, e.promptVersion());
        s.setInt(9, e.streamed() ? 1 : 0);
        s.setString(10, e.cacheOutcome());
        if (e.similarity() == null) {
            s.setNull(11, Types.REAL);
        } else {
            s.setDouble(11, e.similarity());
        }
        setInt(s, 12, e.inputTokens());
        setInt(s, 13, e.outputTokens());
        s.setString(14, text(e.costUsd()));
        s.setString(15, text(e.savedUsd()));
        setInt(s, 16, e.ttfbMs());
        setInt(s, 17, e.totalMs());
        setInt(s, 18, e.attemptCount());
        s.setString(19, String.join(CHAIN_SEPARATOR, e.failoverChain()));
        s.setString(20, e.status());
        s.setString(21, e.errorCode());
        s.setString(22, e.createdAt().toString());
        s.setLong(23, nanosOf(e.createdAt()));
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
                Instant.parse(rs.getString("created_at")));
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
