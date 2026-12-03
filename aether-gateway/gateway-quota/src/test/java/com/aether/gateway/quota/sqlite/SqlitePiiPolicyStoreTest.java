package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.quota.PiiPolicyStoreContract;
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
import java.util.EnumSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SqlitePiiPolicyStoreTest extends PiiPolicyStoreContract {

    private static final InstantSource CLOCK = InstantSource.fixed(Instant.parse("2026-11-01T00:00:00Z"));

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);
    private SqliteApiKeyStore store = new SqliteApiKeyStore(database, CLOCK);

    @Override
    protected PiiPolicyStore store() {
        return new PiiPolicyStore(store, store, store);
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void aKeysPiiPolicySurvivesARestart() {
        String keyId = store.create("durable-pii", List.of(), null, null, null, null).summary().id();
        var policy = new PiiPolicy(PiiMode.REDACT, EnumSet.of(PiiCategory.EMAIL, PiiCategory.IBAN));
        store.update(keyId, policy);

        database.close();
        database = LiteSchema.open(dataDir);
        store = new SqliteApiKeyStore(database, CLOCK);

        assertThat(store.policyFor(keyId)).isEqualTo(policy);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-pii");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
