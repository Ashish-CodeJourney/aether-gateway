package com.aether.gateway.observability;

import com.aether.gateway.core.domain.experiment.ShadowRecord;
import com.aether.gateway.core.domain.experiment.ShadowStats;
import com.aether.gateway.core.port.ShadowRecordPort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Issue #29: shadow records in Postgres (Flyway V30). */
public class JdbcShadowRecordStore implements ShadowRecordPort {

    private static final String COLUMNS = """
            id, route_alias, candidate_route, api_key_id, status, error_code, primary_latency_ms, latency_ms,
            input_tokens, output_tokens, cost_usd, primary_output, output, judge_score, judge_cost_usd, created_at""";

    private final JdbcClient jdbcClient;

    public JdbcShadowRecordStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void save(ShadowRecord r) {
        jdbcClient.sql("INSERT INTO shadow_record (" + COLUMNS + """
                        ) VALUES (:id, :route, :candidate, :apiKeyId, :status, :errorCode, :primaryLatencyMs, :latencyMs,
                                  :inputTokens, :outputTokens, :costUsd, :primaryOutput, :output, :judgeScore, :judgeCostUsd, :createdAt)
                        """)
                .param("id", r.id())
                .param("route", r.route())
                .param("candidate", r.candidateRoute())
                .param("apiKeyId", r.apiKeyId())
                .param("status", r.status())
                .param("errorCode", r.errorCode())
                .param("primaryLatencyMs", r.primaryLatencyMs())
                .param("latencyMs", r.latencyMs())
                .param("inputTokens", r.inputTokens())
                .param("outputTokens", r.outputTokens())
                .param("costUsd", r.costUsd())
                .param("primaryOutput", r.primaryOutput())
                .param("output", r.output())
                .param("judgeScore", r.judgeScore())
                .param("judgeCostUsd", r.judgeCostUsd())
                .param("createdAt", Timestamp.from(r.createdAt()))
                .update();
    }

    @Override
    public BigDecimal spentSince(String route, Instant since) {
        return jdbcClient.sql("""
                        SELECT COALESCE(SUM(cost_usd + judge_cost_usd), 0) FROM shadow_record
                        WHERE route_alias = :route AND created_at >= :since
                        """)
                .param("route", route)
                .param("since", Timestamp.from(since))
                .query(BigDecimal.class)
                .single();
    }

    @Override
    public List<ShadowRecord> recent(String route, int limit) {
        return jdbcClient.sql("SELECT " + COLUMNS + " FROM shadow_record WHERE route_alias = :route ORDER BY created_at DESC, sequence DESC LIMIT :limit")
                .param("route", route)
                .param("limit", Math.max(0, limit))
                .query((rs, rowNum) -> record(rs))
                .list();
    }

    @Override
    public int deleteOlderThan(Instant cutoff) {
        return jdbcClient.sql("DELETE FROM shadow_record WHERE created_at < :cutoff")
                .param("cutoff", Timestamp.from(cutoff))
                .update();
    }

    @Override
    public List<ShadowStats> shadowStats() {
        return jdbcClient.sql("""
                        SELECT route_alias, candidate_route,
                               COUNT(*) AS mirrored,
                               COUNT(*) FILTER (WHERE status <> 'OK') AS errors,
                               COALESCE(SUM(latency_ms), 0) AS latency_ms,
                               COALESCE(SUM(primary_latency_ms), 0) AS primary_latency_ms,
                               COALESCE(SUM(cost_usd + judge_cost_usd), 0) AS cost_usd,
                               COUNT(judge_score) AS judged,
                               COALESCE(SUM(judge_score), 0) AS judge_score
                        FROM shadow_record
                        GROUP BY route_alias, candidate_route
                        ORDER BY route_alias, candidate_route
                        """)
                .query((rs, rowNum) -> new ShadowStats(
                        rs.getString("route_alias"), rs.getString("candidate_route"), rs.getLong("mirrored"), rs.getLong("errors"),
                        rs.getLong("latency_ms"), rs.getLong("primary_latency_ms"), rs.getBigDecimal("cost_usd"),
                        rs.getLong("judged"), rs.getLong("judge_score")))
                .list();
    }

    private static ShadowRecord record(ResultSet rs) throws SQLException {
        int judgeScore = rs.getInt("judge_score");
        boolean unjudged = rs.wasNull();
        return new ShadowRecord(
                rs.getObject("id", UUID.class), rs.getString("route_alias"), rs.getString("candidate_route"),
                rs.getString("api_key_id"), rs.getString("status"), rs.getString("error_code"),
                rs.getInt("primary_latency_ms"), rs.getInt("latency_ms"), rs.getInt("input_tokens"), rs.getInt("output_tokens"),
                rs.getBigDecimal("cost_usd"), rs.getString("primary_output"), rs.getString("output"),
                unjudged ? null : judgeScore, rs.getBigDecimal("judge_cost_usd"), rs.getTimestamp("created_at").toInstant());
    }
}
