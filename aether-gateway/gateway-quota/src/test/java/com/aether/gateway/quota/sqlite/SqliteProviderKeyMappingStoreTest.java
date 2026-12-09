package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.port.ProviderKeyMappingStorePort;
import com.aether.gateway.quota.ProviderKeyMappingStoreContract;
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

import static org.assertj.core.api.Assertions.assertThat;

class SqliteProviderKeyMappingStoreTest extends ProviderKeyMappingStoreContract {

    private static final InstantSource CLOCK = InstantSource.fixed(Instant.parse("2026-12-01T00:00:00Z"));

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);

    @Override
    protected ProviderKeyMappingStorePort store() {
        return new SqliteProviderKeyMappingStore(database);
    }

    @Override
    protected String existingKeyId() {
        return new SqliteApiKeyStore(database, CLOCK).create("byok", List.of(), null, null, null, null).summary().id();
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void aMappingSurvivesARestart() {
        String keyId = existingKeyId();
        new SqliteProviderKeyMappingStore(database).save(keyId, Map.of("openai-main", "team-a-openai"));

        database.close();
        database = LiteSchema.open(dataDir);

        assertThat(new SqliteProviderKeyMappingStore(database).find(keyId))
                .containsExactlyEntriesOf(Map.of("openai-main", "team-a-openai"));
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-byok");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
