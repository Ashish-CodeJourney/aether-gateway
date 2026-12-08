package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.domain.mcp.McpCallOutcome;
import com.aether.gateway.core.domain.mcp.McpToolCall;
import com.aether.gateway.core.port.McpToolCallLogPort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class SqliteMcpToolCallLog implements McpToolCallLogPort {

    private final SqliteDatabase database;

    public SqliteMcpToolCallLog(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public void record(McpToolCall call) {
        database.write(c -> {
            try (PreparedStatement insert = c.prepareStatement("""
                    INSERT INTO mcp_tool_call (id, api_key_id, server_name, tool_name, arguments_sha256, duration_ms,
                                               outcome, session_id, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                insert.setString(1, call.id().toString());
                insert.setString(2, call.apiKeyId());
                insert.setString(3, call.server());
                insert.setString(4, call.tool());
                insert.setString(5, call.argumentsSha256());
                insert.setLong(6, call.durationMs());
                insert.setString(7, call.outcome().wireName());
                insert.setString(8, call.sessionId());
                insert.setString(9, call.createdAt().toString());
                return insert.executeUpdate();
            }
        });
    }

    @Override
    public List<McpToolCall> recent(int limit) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("""
                    SELECT id, api_key_id, server_name, tool_name, arguments_sha256, duration_ms, outcome, session_id, created_at
                    FROM mcp_tool_call ORDER BY sequence DESC LIMIT ?
                    """)) {
                select.setInt(1, Math.max(0, limit));
                List<McpToolCall> rows = new ArrayList<>();
                try (ResultSet rs = select.executeQuery()) {
                    while (rs.next()) {
                        rows.add(new McpToolCall(
                                UUID.fromString(rs.getString(1)), rs.getString(2), rs.getString(3), rs.getString(4),
                                rs.getString(5), rs.getLong(6), McpCallOutcome.parse(rs.getString(7)), rs.getString(8),
                                Instant.parse(rs.getString(9))));
                    }
                }
                return List.copyOf(rows);
            }
        });
    }
}
