package com.aether.gateway.registry.sqlite;

import com.aether.gateway.core.domain.mcp.McpServer;
import com.aether.gateway.core.port.McpServerRegistryPort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class SqliteMcpServerRegistry implements McpServerRegistryPort {

    private static final String SELECT = "SELECT name, url, credential_env, created_at FROM mcp_server";

    private final SqliteDatabase database;

    public SqliteMcpServerRegistry(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public boolean register(McpServer server) {
        return database.write(c -> {
            try (PreparedStatement insert = c.prepareStatement("""
                    INSERT INTO mcp_server (name, url, credential_env, created_at) VALUES (?, ?, ?, ?)
                    ON CONFLICT (name) DO NOTHING
                    """)) {
                insert.setString(1, server.name());
                insert.setString(2, server.url());
                insert.setString(3, server.credentialEnv());
                insert.setString(4, server.createdAt().toString());
                return insert.executeUpdate() == 1;
            }
        });
    }

    @Override
    public Optional<McpServer> find(String name) {
        return database.read(c -> query(c, SELECT + " WHERE name = ?", name).stream().findFirst());
    }

    @Override
    public List<McpServer> list() {
        return database.read(c -> query(c, SELECT + " ORDER BY name", null));
    }

    @Override
    public boolean delete(String name) {
        return database.write(c -> {
            try (PreparedStatement delete = c.prepareStatement("DELETE FROM mcp_server WHERE name = ?")) {
                delete.setString(1, name);
                return delete.executeUpdate() > 0;
            }
        });
    }

    private static List<McpServer> query(Connection c, String sql, String parameter) throws SQLException {
        try (PreparedStatement select = c.prepareStatement(sql)) {
            if (parameter != null) {
                select.setString(1, parameter);
            }
            List<McpServer> rows = new ArrayList<>();
            try (ResultSet rs = select.executeQuery()) {
                while (rs.next()) {
                    rows.add(new McpServer(rs.getString(1), rs.getString(2), rs.getString(3), Instant.parse(rs.getString(4))));
                }
            }
            return List.copyOf(rows);
        }
    }
}
