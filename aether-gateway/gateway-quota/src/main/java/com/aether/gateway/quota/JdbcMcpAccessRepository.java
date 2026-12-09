package com.aether.gateway.quota;

import com.aether.gateway.core.domain.mcp.McpAccessPolicy;
import com.aether.gateway.core.port.McpAccessPort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class JdbcMcpAccessRepository implements McpAccessPort {

    private record Grant(String server, Set<String> tools) {
    }

    private final JdbcClient jdbcClient;

    public JdbcMcpAccessRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public Optional<McpAccessPolicy> mcpAccessFor(String keyId) {
        return parseId(keyId).filter(this::keyExists).map(this::readPolicy);
    }

    @Override
    public boolean updateMcpAccess(String keyId, McpAccessPolicy policy) {
        Optional<UUID> id = parseId(keyId).filter(this::keyExists);
        id.ifPresent(uuid -> replaceGrants(uuid, policy));
        return id.isPresent();
    }

    private void replaceGrants(UUID id, McpAccessPolicy policy) {
        jdbcClient.sql("UPDATE api_key SET mcp_tool_calls_per_minute = :limit WHERE id = :id")
                .param("id", id)
                .param("limit", policy.toolCallsPerMinute().isPresent() ? policy.toolCallsPerMinute().getAsInt() : null, java.sql.Types.INTEGER)
                .update();
        List<Map.Entry<String, Set<String>>> grants = List.copyOf(policy.toolsByServer().entrySet());
        jdbcClient.sql("""
                        WITH upserted AS (
                            INSERT INTO api_key_mcp_access (api_key_id, server_name, tools)
                            SELECT :id, g.server_name, string_to_array(g.tools, ',')
                            FROM unnest(CAST(:servers AS TEXT[]), CAST(:tools AS TEXT[])) AS g(server_name, tools)
                            ON CONFLICT (api_key_id, server_name) DO UPDATE SET tools = EXCLUDED.tools
                            RETURNING server_name
                        )
                        DELETE FROM api_key_mcp_access
                        WHERE api_key_id = :id AND NOT (server_name = ANY (CAST(:servers AS TEXT[])))
                        """)
                .param("id", id)
                .param("servers", grants.stream().map(Map.Entry::getKey).toArray(String[]::new))
                .param("tools", grants.stream()
                        .map(g -> g.getValue().stream().sorted().collect(Collectors.joining(",")))
                        .toArray(String[]::new))
                .update();
    }

    private boolean keyExists(UUID id) {
        return jdbcClient.sql("SELECT count(*) FROM api_key WHERE id = :id").param("id", id).query(Long.class).single() > 0;
    }

    private McpAccessPolicy readPolicy(UUID id) {
        List<Grant> grants = jdbcClient.sql("SELECT server_name, tools FROM api_key_mcp_access WHERE api_key_id = :id")
                .param("id", id)
                .query((rs, rowNum) -> new Grant(
                        rs.getString("server_name"),
                        Stream.of((String[]) rs.getArray("tools").getArray()).collect(Collectors.toUnmodifiableSet())))
                .list();
        Integer limit = jdbcClient.sql("SELECT mcp_tool_calls_per_minute FROM api_key WHERE id = :id")
                .param("id", id)
                .query((rs, rowNum) -> (Integer) rs.getObject(1))
                .optional().orElse(null);
        return new McpAccessPolicy(grants.stream().collect(Collectors.toUnmodifiableMap(Grant::server, Grant::tools)),
                limit == null ? java.util.OptionalInt.empty() : java.util.OptionalInt.of(limit));
    }

    private static Optional<UUID> parseId(String keyId) {
        try {
            return Optional.of(UUID.fromString(keyId));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
