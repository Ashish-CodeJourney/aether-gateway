package com.aether.gateway.sqlite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Comparator;

import static org.assertj.core.api.Assertions.assertThat;

class LiteSchemaTest {

    private static int latestVersion() {
        return LiteSchema.MIGRATIONS.getLast().version();
    }

    @Test
    void migrationVersionsStartAtOneAndStrictlyIncrease() {
        assertThat(LiteSchema.MIGRATIONS.getFirst().version()).isEqualTo(1);
        assertThat(LiteSchema.MIGRATIONS).extracting(SqliteMigration::version)
                .doesNotHaveDuplicates()
                .isSortedAccordingTo(Comparator.naturalOrder());
    }

    @Test
    void openingAppliesTheWholeSchemaAndReopeningIsANoOp(@TempDir Path dataDir) {
        int latest = LiteSchema.MIGRATIONS.getLast().version();
        try (var db = LiteSchema.open(dataDir)) {
            assertThat(db.schemaVersion()).isEqualTo(latestVersion());
        }
        try (var db = LiteSchema.open(dataDir)) {
            assertThat(db.schemaVersion()).isEqualTo(latestVersion());
        }
    }

    @Test
    void aDatabaseAtVersion16GainsTheIpAllowlistTableOnUpgrade(@TempDir Path dataDir) {
        SqliteDatabase.open(dataDir, LiteSchema.MIGRATIONS.stream().filter(m -> m.version() <= 16).toList()).close();

        SqliteDatabase upgraded = LiteSchema.open(dataDir);
        try {
            assertThat(upgraded.schemaVersion()).isEqualTo(latestVersion());
            assertThat(upgraded.<Integer>read(c -> c.createStatement().executeQuery(
                    "SELECT count(*) FROM api_key_ip_allowlist").getInt(1))).isZero();
            assertThat(upgraded.<Integer>read(c -> c.createStatement().executeQuery(
                    "SELECT count(*) FROM provider_credential").getInt(1))).isZero();
        } finally {
            upgraded.close();
        }
    }

    @Test
    void aDatabaseAtVersion17GainsTheCustomerBudgetTableOnUpgrade(@TempDir Path dataDir) {
        SqliteDatabase.open(dataDir, LiteSchema.MIGRATIONS.stream().filter(m -> m.version() <= 17).toList()).close();

        SqliteDatabase upgraded = LiteSchema.open(dataDir);
        try {
            assertThat(upgraded.schemaVersion()).isEqualTo(latestVersion());
            assertThat(upgraded.<Integer>read(c -> c.createStatement().executeQuery(
                    "SELECT count(*) FROM api_key_customer_budget").getInt(1))).isZero();
        } finally {
            upgraded.close();
        }
    }

    @Test
    void aDatabaseAtVersion18GainsTheTierSavingsColumnOnUpgrade(@TempDir Path dataDir) {
        SqliteDatabase.open(dataDir, LiteSchema.MIGRATIONS.stream().filter(m -> m.version() <= 18).toList()).close();

        SqliteDatabase upgraded = LiteSchema.open(dataDir);
        try {
            assertThat(upgraded.schemaVersion()).isEqualTo(latestVersion());
            assertThat(upgraded.<Integer>read(c -> c.createStatement().executeQuery(
                    "SELECT count(tier_savings_usd) FROM request_log").getInt(1))).isZero();
        } finally {
            upgraded.close();
        }
    }

    @Test
    void aDatabaseAtVersion19GainsTheProviderKeyMappingTableOnUpgrade(@TempDir Path dataDir) {
        SqliteDatabase.open(dataDir, LiteSchema.MIGRATIONS.stream().filter(m -> m.version() <= 19).toList()).close();

        SqliteDatabase upgraded = LiteSchema.open(dataDir);
        try {
            assertThat(upgraded.schemaVersion()).isEqualTo(latestVersion());
            assertThat(upgraded.<Integer>read(c -> c.createStatement().executeQuery(
                    "SELECT count(*) FROM api_key_provider_credential").getInt(1))).isZero();
        } finally {
            upgraded.close();
        }
    }

    @Test
    void aDatabaseAtVersion20GainsTheSpendAnomalyTableOnUpgrade(@TempDir Path dataDir) {
        SqliteDatabase.open(dataDir, LiteSchema.MIGRATIONS.stream().filter(m -> m.version() <= 20).toList()).close();

        SqliteDatabase upgraded = LiteSchema.open(dataDir);
        try {
            assertThat(upgraded.schemaVersion()).isEqualTo(latestVersion());
            assertThat(upgraded.<Integer>read(c -> c.createStatement().executeQuery(
                    "SELECT count(*) FROM api_key_spend_anomaly").getInt(1))).isZero();
        } finally {
            upgraded.close();
        }
    }

    @Test
    void aDatabaseAtVersion21GainsTheToolResultFlagsColumnOnUpgrade(@TempDir Path dataDir) {
        SqliteDatabase.open(dataDir, LiteSchema.MIGRATIONS.stream().filter(m -> m.version() <= 21).toList()).close();

        SqliteDatabase upgraded = LiteSchema.open(dataDir);
        try {
            assertThat(upgraded.<Integer>read(c -> c.createStatement().executeQuery(
                    "SELECT count(*) FROM pragma_table_info('request_log') WHERE name = 'tool_result_flags'").getInt(1))).isEqualTo(1);
        } finally {
            upgraded.close();
        }
    }

    @Test
    void aDatabaseBeforeVersion25GainsTheShadowRecordTableOnUpgrade(@TempDir Path dataDir) {
        SqliteDatabase.open(dataDir, LiteSchema.MIGRATIONS.stream().filter(m -> m.version() < 25).toList()).close();

        SqliteDatabase upgraded = LiteSchema.open(dataDir);
        try {
            assertThat(upgraded.schemaVersion()).isEqualTo(latestVersion());
            assertThat(upgraded.<Integer>read(c -> c.createStatement().executeQuery(
                    "SELECT count(*) FROM shadow_record").getInt(1))).isZero();
        } finally {
            upgraded.close();
        }
    }

    @Test
    void aDatabaseBeforeVersion28GainsTheLinkedRequestColumnOnUpgrade(@TempDir Path dataDir) {
        SqliteDatabase.open(dataDir, LiteSchema.MIGRATIONS.stream().filter(m -> m.version() < 28).toList()).close();

        SqliteDatabase upgraded = LiteSchema.open(dataDir);
        try {
            assertThat(upgraded.schemaVersion()).isEqualTo(latestVersion());
            assertThat(upgraded.<Integer>read(c -> c.createStatement().executeQuery(
                    "SELECT count(linked_request_id) FROM request_log").getInt(1))).isZero();
        } finally {
            upgraded.close();
        }
    }
}
