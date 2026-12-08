package com.aether.gateway.registry;

import com.aether.gateway.core.domain.mcp.McpServer;
import com.aether.gateway.core.port.McpServerRegistryPort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

public class JdbcMcpServerRegistry implements McpServerRegistryPort {

    private static final String SELECT = "SELECT name, url, credential_env, created_at FROM mcp_server";

    private final JdbcClient jdbcClient;

    public JdbcMcpServerRegistry(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public boolean register(McpServer server) {
        return jdbcClient.sql("""
                        INSERT INTO mcp_server (name, url, credential_env, created_at) VALUES (:name, :url, :credentialEnv, :createdAt)
                        ON CONFLICT (name) DO NOTHING
                        """)
                .param("name", server.name())
                .param("url", server.url())
                .param("credentialEnv", server.credentialEnv())
                .param("createdAt", Timestamp.from(server.createdAt()))
                .update() == 1;
    }

    @Override
    public Optional<McpServer> find(String name) {
        return jdbcClient.sql(SELECT + " WHERE name = :name").param("name", name).query(JdbcMcpServerRegistry::toServer).optional();
    }

    @Override
    public List<McpServer> list() {
        return jdbcClient.sql(SELECT + " ORDER BY name").query(JdbcMcpServerRegistry::toServer).list();
    }

    @Override
    public boolean delete(String name) {
        return jdbcClient.sql("DELETE FROM mcp_server WHERE name = :name").param("name", name).update() > 0;
    }

    private static McpServer toServer(ResultSet rs, int rowNum) throws SQLException {
        return new McpServer(
                rs.getString("name"), rs.getString("url"), rs.getString("credential_env"),
                rs.getTimestamp("created_at").toInstant());
    }
}
