package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.anomaly.AnomalyAction;
import com.aether.gateway.core.domain.anomaly.SpendAnomalySettings;
import com.aether.gateway.core.port.SpendAnomalyStorePort;
import com.aether.gateway.quota.SpendAnomalyStoreContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteSpendAnomalyStoreTest extends SpendAnomalyStoreContract {

    private static final InstantSource CLOCK = InstantSource.fixed(Instant.parse("2026-12-01T00:00:00Z"));

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);

    @Override
    protected SpendAnomalyStorePort store() {
        return new SqliteSpendAnomalyStore(database);
    }

    @Override
    protected String existingKeyId() {
        return new SqliteApiKeyStore(database, CLOCK).create("spend-anomaly", List.of(), null, null, null, null).summary().id();
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void aPauseSurvivesARestart() {
        String keyId = existingKeyId();
        new SqliteSpendAnomalyStore(database).configure(keyId, new SpendAnomalySettings(AnomalyAction.BLOCK, new BigDecimal("3"), BigDecimal.ONE));
        new SqliteSpendAnomalyStore(database).recordAlert(keyId, Instant.parse("2026-12-01T10:00:00Z"), true);

        database.close();
        database = LiteSchema.open(dataDir);

        assertThat(new SqliteSpendAnomalyStore(database).find(keyId)).hasValueSatisfying(state -> assertThat(state.paused()).isTrue());
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-spend-anomaly");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
