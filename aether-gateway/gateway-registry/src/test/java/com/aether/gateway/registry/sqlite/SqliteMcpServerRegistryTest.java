package com.aether.gateway.registry.sqlite;

import com.aether.gateway.core.domain.mcp.McpServer;
import com.aether.gateway.core.port.McpServerRegistryPort;
import com.aether.gateway.registry.McpServerRegistryContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteMcpServerRegistryTest extends McpServerRegistryContract {

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);
    private SqliteMcpServerRegistry registry = new SqliteMcpServerRegistry(database);

    @Override
    protected McpServerRegistryPort registry() {
        return registry;
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void registeredServersSurviveARestart() {
        var server = new McpServer("github", "https://mcp.example.com/mcp", "GITHUB_MCP_TOKEN", Instant.parse("2026-12-01T09:30:00Z"));
        registry.register(server);

        database.close();
        database = LiteSchema.open(dataDir);
        registry = new SqliteMcpServerRegistry(database);

        assertThat(registry.find("github")).contains(server);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-mcp-servers");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
