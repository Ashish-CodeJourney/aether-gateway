package com.aether.gateway.sqlite;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class LiteSchemaTest {

    @Test
    void migrationVersionsAreContiguousFromOne() {
        assertThat(LiteSchema.MIGRATIONS).extracting(SqliteMigration::version)
                .containsExactlyElementsOf(IntStream.rangeClosed(1, LiteSchema.MIGRATIONS.size()).boxed().toList());
    }

    @Test
    void openingAppliesTheWholeSchemaAndReopeningIsANoOp(@TempDir Path dataDir) {
        try (var db = LiteSchema.open(dataDir)) {
            assertThat(db.schemaVersion()).isEqualTo(LiteSchema.MIGRATIONS.size());
        }
        try (var db = LiteSchema.open(dataDir)) {
            assertThat(db.schemaVersion()).isEqualTo(LiteSchema.MIGRATIONS.size());
        }
    }
}
