package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.port.CustomerBudgetStorePort;
import com.aether.gateway.quota.CustomerBudgetStoreContract;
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

class SqliteCustomerBudgetStoreTest extends CustomerBudgetStoreContract {

    private static final InstantSource CLOCK = InstantSource.fixed(Instant.parse("2026-12-01T00:00:00Z"));

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);

    @Override
    protected CustomerBudgetStorePort store() {
        return new SqliteCustomerBudgetStore(database);
    }

    @Override
    protected String existingKeyId() {
        return new SqliteApiKeyStore(database, CLOCK).create("customer-budgets", List.of(), null, null, null, null).summary().id();
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void budgetsSurviveARestart() {
        String keyId = existingKeyId();
        new SqliteCustomerBudgetStore(database).save(keyId, new CustomerBudgets(java.math.BigDecimal.TEN, java.util.Map.of("acme", java.math.BigDecimal.ONE)));

        database.close();
        database = LiteSchema.open(dataDir);

        assertThat(new SqliteCustomerBudgetStore(database).find(keyId)).isEqualTo(new CustomerBudgets(java.math.BigDecimal.TEN, java.util.Map.of("acme", java.math.BigDecimal.ONE)));
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-customer-budgets");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
