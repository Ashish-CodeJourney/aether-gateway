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
}
