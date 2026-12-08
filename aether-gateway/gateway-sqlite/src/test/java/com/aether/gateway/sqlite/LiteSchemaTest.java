package com.aether.gateway.sqlite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class LiteSchemaTest {

    @Test
    void migrationVersionsStartAtOneAndStrictlyIncrease() {
        var versions = LiteSchema.MIGRATIONS.stream().map(SqliteMigration::version).toList();
        assertThat(versions.getFirst()).isEqualTo(1);
        assertThat(IntStream.range(1, versions.size())).allMatch(i -> versions.get(i) > versions.get(i - 1));
    }

    @Test
    void openingAppliesTheWholeSchemaAndReopeningIsANoOp(@TempDir Path dataDir) {
        int latest = LiteSchema.MIGRATIONS.getLast().version();
        try (var db = LiteSchema.open(dataDir)) {
            assertThat(db.schemaVersion()).isEqualTo(latest);
        }
        try (var db = LiteSchema.open(dataDir)) {
            assertThat(db.schemaVersion()).isEqualTo(latest);
        }
    }
}
