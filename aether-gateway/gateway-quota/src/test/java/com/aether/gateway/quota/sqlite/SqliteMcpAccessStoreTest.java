package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.mcp.McpAccessPolicy;
import com.aether.gateway.quota.McpAccessStoreContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteMcpAccessStoreTest extends McpAccessStoreContract {

    private static final InstantSource CLOCK = InstantSource.fixed(Instant.parse("2026-12-01T00:00:00Z"));

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);
    private SqliteApiKeyStore store = new SqliteApiKeyStore(database, CLOCK);

    @Override
    protected McpAccessStore store() {
        return new McpAccessStore(store, store);
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void grantsSurviveARestart() {
        String keyId = store.create("durable-mcp", List.of(), null, null, null, null).summary().id();
        var policy = new McpAccessPolicy(Map.of("github", Set.of("get_issue", "search_issues")));
        store.updateMcpAccess(keyId, policy);

        database.close();
        database = LiteSchema.open(dataDir);
        store = new SqliteApiKeyStore(database, CLOCK);

        assertThat(store.mcpAccessFor(keyId)).contains(policy);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-mcp-access");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
