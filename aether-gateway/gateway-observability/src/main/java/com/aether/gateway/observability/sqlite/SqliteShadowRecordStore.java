package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.domain.experiment.ShadowRecord;
import com.aether.gateway.core.domain.experiment.ShadowStats;
import com.aether.gateway.core.port.ShadowRecordPort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Issue #29: shadow records in the lite data file (LiteSchema migration 25). Money is stored as decimal text. */
public class SqliteShadowRecordStore implements ShadowRecordPort {

    private static final String COLUMNS = """
            id, route_alias, candidate_route, api_key_id, status, error_code, primary_latency_ms, latency_ms,
            input_tokens, output_tokens, cost_usd, primary_output, output, judge_score, judge_cost_usd, created_at""";

    private final SqliteDatabase database;

    public SqliteShadowRecordStore(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public void save(ShadowRecord r) {
        database.write(c -> {
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT INTO shadow_record (" + COLUMNS + ", created_at_millis) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                insert.setString(1, r.id().toString());
                insert.setString(2, r.route());
                insert.setString(3, r.candidateRoute());
                insert.setString(4, r.apiKeyId());
                insert.setString(5, r.status());
                insert.setString(6, r.errorCode());
                insert.setInt(7, r.primaryLatencyMs());
                insert.setInt(8, r.latencyMs());
                insert.setInt(9, r.inputTokens());
                insert.setInt(10, r.outputTokens());
                insert.setString(11, r.costUsd().toPlainString());
                insert.setString(12, r.primaryOutput());
                insert.setString(13, r.output());
                if (r.judgeScore() == null) {
                    insert.setNull(14, Types.INTEGER);
                } else {
                    insert.setInt(14, r.judgeScore());
                }
                insert.setString(15, r.judgeCostUsd().toPlainString());
                insert.setString(16, r.createdAt().toString());
                insert.setLong(17, r.createdAt().toEpochMilli());
                return insert.executeUpdate();
            }
        });
    }

    @Override
    public BigDecimal spentSince(String route, Instant since) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement(
                    "SELECT cost_usd, judge_cost_usd FROM shadow_record WHERE route_alias = ? AND created_at_millis >= ?")) {
                select.setString(1, route);
                select.setLong(2, since.toEpochMilli());
                BigDecimal total = BigDecimal.ZERO;
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        total = total.add(new BigDecimal(rs.getString(1))).add(new BigDecimal(rs.getString(2)));
                    }
                }
                return total;
            }
        });
    }

    @Override
    public List<ShadowRecord> recent(String route, int limit) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT " + COLUMNS
                    + " FROM shadow_record WHERE route_alias = ? ORDER BY created_at_millis DESC, sequence DESC LIMIT ?")) {
                select.setString(1, route);
                select.setInt(2, Math.max(0, limit));
                return records(select);
            }
        });
    }

    @Override
    public int deleteOlderThan(Instant cutoff) {
        return database.write(c -> {
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM shadow_record WHERE created_at_millis < ?")) {
                delete.setLong(1, cutoff.toEpochMilli());
                return delete.executeUpdate();
            }
        });
    }

    @Override
    public List<ShadowStats> shadowStats() {
        return ShadowStats.totalsOf(database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("SELECT " + COLUMNS + " FROM shadow_record")) {
                return records(select);
            }
        }));
    }

    private static List<ShadowRecord> records(PreparedStatement select) throws SQLException {
        List<ShadowRecord> rows = new ArrayList<>();
        try (ResultSet rs = select.executeQuery()) {
            while (rs.next()) {
                int judgeScore = rs.getInt("judge_score");
                rows.add(new ShadowRecord(
                        UUID.fromString(rs.getString("id")), rs.getString("route_alias"), rs.getString("candidate_route"),
                        rs.getString("api_key_id"), rs.getString("status"), rs.getString("error_code"),
                        rs.getInt("primary_latency_ms"), rs.getInt("latency_ms"), rs.getInt("input_tokens"), rs.getInt("output_tokens"),
                        new BigDecimal(rs.getString("cost_usd")), rs.getString("primary_output"), rs.getString("output"),
                        rs.wasNull() ? null : judgeScore, new BigDecimal(rs.getString("judge_cost_usd")),
                        Instant.parse(rs.getString("created_at"))));
            }
        }
        return List.copyOf(rows);
    }
}
