package com.aether.gateway.observability;

import com.aether.gateway.core.domain.RequestLogCursor;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.SessionSummary;
import com.aether.gateway.core.port.RequestLogQueryPort;
import com.aether.gateway.core.port.SessionQueryPort;
import com.aether.gateway.core.port.TierSavingsQueryPort;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger.RouteSavings;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

/** Read-only counterpart to {@link JdbcRequestLogWriter}; the console's request explorer screen. */
public class JdbcRequestLogQueryRepository implements RequestLogQueryPort, SessionQueryPort, TierSavingsQueryPort,
        com.aether.gateway.core.port.AbArmStatsQueryPort {

    private static final String SELECT_ENTRIES = """
            SELECT id, api_key_id, trace_id, route_alias, provider, model,
                   prompt_id, prompt_version, streamed, cache_outcome, similarity,
                   input_tokens, output_tokens, cost_usd, saved_usd,
                   ttfb_ms, total_ms, attempt_count, failover_chain,
                   status, error_code, created_at, session_id, tool_calls, tier, tier_classified, ab_arm, customer_id, feature_id, tier_savings_usd, tool_result_flags, linked_request_id
            FROM request_log
            """;

    private final JdbcClient jdbcClient;

    public JdbcRequestLogQueryRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public List<RequestLogEntry> olderThan(RequestLogCursor cursor, int limit) {
        return jdbcClient.sql(SELECT_ENTRIES + """
                        WHERE (created_at, id) < (:createdAt, :id)
                        ORDER BY created_at DESC, id DESC
                        LIMIT :limit
                        """)
                .param("createdAt", OffsetDateTime.ofInstant(cursor.createdAt(), ZoneOffset.UTC))
                .param("id", cursor.id())
                .param("limit", limit)
                .query(this::toEntry)
                .list();
    }

    @Override
    public List<RequestLogEntry> recent(int limit) {
        return jdbcClient.sql(SELECT_ENTRIES + """
                        ORDER BY created_at DESC, id DESC
                        LIMIT :limit
                        """)
                .param("limit", limit)
                .query(this::toEntry)
                .list();
    }

    private RequestLogEntry toEntry(ResultSet rs, int rowNum) throws SQLException {
        String[] failoverChain = rs.getArray("failover_chain") != null
                ? (String[]) rs.getArray("failover_chain").getArray()
                : new String[0];
        String promptIdStr = rs.getString("prompt_id");
        return new RequestLogEntry(
                UUID.fromString(rs.getString("id")),
                UUID.fromString(rs.getString("api_key_id")),
                rs.getString("trace_id"),
                rs.getString("route_alias"),
                rs.getString("provider"),
                rs.getString("model"),
                promptIdStr != null ? UUID.fromString(promptIdStr) : null,
                (Integer) rs.getObject("prompt_version"),
                rs.getBoolean("streamed"),
                rs.getString("cache_outcome"),
                similarityOf(rs),
                (Integer) rs.getObject("input_tokens"),
                (Integer) rs.getObject("output_tokens"),
                rs.getBigDecimal("cost_usd"),
                rs.getBigDecimal("saved_usd"),
                (Integer) rs.getObject("ttfb_ms"),
                (Integer) rs.getObject("total_ms"),
                (Integer) rs.getObject("attempt_count"),
                List.of(failoverChain),
                rs.getString("status"),
                rs.getString("error_code"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getString("session_id"),
                List.of((String[]) rs.getArray("tool_calls").getArray()),
                rs.getString("tier"),
                rs.getString("tier_classified"),
                rs.getString("ab_arm"),
                rs.getString("customer_id"),
                rs.getString("feature_id"),
                rs.getBigDecimal("tier_savings_usd"),
                List.of((String[]) rs.getArray("tool_result_flags").getArray()),
                rs.getObject("linked_request_id", UUID.class));
    }

    @Override
    public List<com.aether.gateway.core.domain.experiment.ArmStats> abArmStats() {
        return jdbcClient.sql("""
                        SELECT route_alias, ab_arm,
                               COUNT(*) AS requests,
                               COUNT(*) FILTER (WHERE status <> 'OK') AS errors,
                               COALESCE(SUM(total_ms), 0) AS total_ms,
                               COALESCE(SUM(cost_usd), 0) AS cost_usd
                        FROM request_log
                        WHERE ab_arm IS NOT NULL
                        GROUP BY route_alias, ab_arm
                        ORDER BY route_alias, ab_arm
                        """)
                .query((rs, rowNum) -> new com.aether.gateway.core.domain.experiment.ArmStats(
                        rs.getString("route_alias"),
                        rs.getString("ab_arm"),
                        rs.getLong("requests"),
                        rs.getLong("errors"),
                        rs.getLong("total_ms"),
                        rs.getBigDecimal("cost_usd")))
                .list();
    }

    @Override
    public List<RouteSavings> tierSavingsByRoute() {
        return jdbcClient.sql("""
                        SELECT route_alias,
                               COUNT(*) AS requests,
                               COUNT(*) FILTER (WHERE tier = 'cheap') AS cheap_requests,
                               COALESCE(SUM(cost_usd), 0) AS cost_usd,
                               COALESCE(SUM(tier_savings_usd), 0) AS tier_savings_usd
                        FROM request_log
                        WHERE tier IS NOT NULL AND tier_savings_usd IS NOT NULL
                        GROUP BY route_alias
                        ORDER BY route_alias
                        """)
                .query((rs, rowNum) -> new RouteSavings(
                        rs.getString("route_alias"),
                        rs.getLong("requests"),
                        rs.getLong("cheap_requests"),
                        rs.getBigDecimal("cost_usd"),
                        rs.getBigDecimal("tier_savings_usd")))
                .list();
    }

    @Override
    public List<SessionSummary> sessions(UUID apiKeyId, int limit) {
        return jdbcClient.sql("""
                        SELECT session_id,
                               COUNT(*) AS turns,
                               COALESCE(SUM(input_tokens), 0) AS input_tokens,
                               COALESCE(SUM(output_tokens), 0) AS output_tokens,
                               COALESCE(SUM(cost_usd), 0) AS cost_usd,
                               MIN(created_at) AS started_at,
                               MAX(created_at) AS last_activity_at
                        FROM request_log
                        WHERE api_key_id = :apiKeyId AND session_id IS NOT NULL
                        GROUP BY session_id
                        ORDER BY last_activity_at DESC
                        LIMIT :limit
                        """)
                .param("apiKeyId", apiKeyId)
                .param("limit", limit)
                .query((rs, rowNum) -> new SessionSummary(
                        rs.getString("session_id"),
                        rs.getLong("turns"),
                        rs.getLong("input_tokens"),
                        rs.getLong("output_tokens"),
                        rs.getBigDecimal("cost_usd"),
                        rs.getTimestamp("started_at").toInstant(),
                        rs.getTimestamp("last_activity_at").toInstant()))
                .list();
    }

    @Override
    public List<RequestLogEntry> timeline(UUID apiKeyId, String sessionId) {
        return jdbcClient.sql("""
                        SELECT id, api_key_id, trace_id, route_alias, provider, model,
                               prompt_id, prompt_version, streamed, cache_outcome, similarity,
                               input_tokens, output_tokens, cost_usd, saved_usd,
                               ttfb_ms, total_ms, attempt_count, failover_chain,
                               status, error_code, created_at, session_id, tool_calls, tier, tier_classified, ab_arm, customer_id, feature_id, tier_savings_usd, tool_result_flags, linked_request_id
                        FROM request_log
                        WHERE api_key_id = :apiKeyId AND session_id = :sessionId
                        ORDER BY created_at
                        """)
                .param("apiKeyId", apiKeyId)
                .param("sessionId", sessionId)
                .query(this::toEntry)
                .list();
    }

    /**
     * {@code similarity} is a Postgres {@code real} (float4) column;
     * this driver version's {@code getObject(col, Double.class)}
     * rejects that conversion outright ("conversion to class
     * java.lang.Double from float4 not supported"), unlike the
     * documented JDBC 4.1 behaviour - {@code getFloat} + {@code wasNull}
     * is the reliable null-safe read for this column type.
     */
    private static Double similarityOf(ResultSet rs) throws SQLException {
        float value = rs.getFloat("similarity");
        return rs.wasNull() ? null : (double) value;
    }
}
