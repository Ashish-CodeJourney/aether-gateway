package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.IpAllowlist;
import com.aether.gateway.core.port.IpAllowlistStorePort;
import com.aether.gateway.quota.IpAllowlistStoreContract;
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

import static org.assertj.core.api.Assertions.assertThat;

class SqliteIpAllowlistStoreTest extends IpAllowlistStoreContract {

    private static final InstantSource CLOCK = InstantSource.fixed(Instant.parse("2026-12-01T00:00:00Z"));

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);

    @Override
    protected IpAllowlistStorePort store() {
        return new SqliteIpAllowlistStore(database);
    }

    @Override
    protected String existingKeyId() {
        return new SqliteApiKeyStore(database, CLOCK).create("ip-allowlist", List.of(), null, null, null, null).summary().id();
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void anAllowlistSurvivesARestart() {
        String keyId = existingKeyId();
        new SqliteIpAllowlistStore(database).save(keyId, IpAllowlist.of(List.of("10.0.0.0/8")));

        database.close();
        database = LiteSchema.open(dataDir);

        assertThat(new SqliteIpAllowlistStore(database).find(keyId)).isEqualTo(IpAllowlist.of(List.of("10.0.0.0/8")));
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-ip-allowlist");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
