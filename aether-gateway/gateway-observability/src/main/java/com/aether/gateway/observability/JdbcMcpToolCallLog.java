package com.aether.gateway.observability;

import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.mcp.McpToolCall;
import com.aether.gateway.core.port.McpToolCallLogPort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;

public class JdbcMcpToolCallLog implements McpToolCallLogPort {

    private final JdbcClient jdbcClient;

    public JdbcMcpToolCallLog(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public void record(McpToolCall call) {
        jdbcClient.sql("""
                        INSERT INTO mcp_tool_call (id, api_key_id, server_name, tool_name, arguments_sha256, duration_ms,
                                                   outcome, session_id, created_at)
                        VALUES (:id, :apiKeyId, :server, :tool, :hash, :durationMs, :outcome, :sessionId, :createdAt)
                        """)
                .param("id", call.id())
                .param("apiKeyId", call.apiKeyId() == null ? null : UUID.fromString(call.apiKeyId()))
                .param("server", call.server())
                .param("tool", call.tool())
                .param("hash", call.argumentsSha256())
                .param("durationMs", call.durationMs())
                .param("outcome", call.outcome().wireName())
                .param("sessionId", call.sessionId())
                .param("createdAt", Timestamp.from(call.createdAt()))
                .update();
    }

    @Override
    public List<McpToolCall> recent(int limit) {
        return jdbcClient.sql("""
                        SELECT id, api_key_id, server_name, tool_name, arguments_sha256, duration_ms, outcome, session_id, created_at
                        FROM mcp_tool_call ORDER BY created_at DESC LIMIT :limit
                        """)
                .param("limit", Math.max(0, limit))
                .query(JdbcMcpToolCallLog::toCall)
                .list();
    }

    private static McpToolCall toCall(ResultSet rs, int rowNum) throws SQLException {
        String apiKeyId = rs.getString("api_key_id");
        return new McpToolCall(
                rs.getObject("id", UUID.class), apiKeyId, rs.getString("server_name"), rs.getString("tool_name"),
                rs.getString("arguments_sha256"), rs.getLong("duration_ms"), McpCallOutcome.parse(rs.getString("outcome")),
                rs.getString("session_id"), rs.getTimestamp("created_at").toInstant());
    }
}
