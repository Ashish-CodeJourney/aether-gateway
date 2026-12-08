package com.aether.gateway.registry.sqlite;

import com.aether.gateway.core.domain.eval.EvalCase;
import com.aether.gateway.core.domain.eval.EvaluationSuite;
import com.aether.gateway.core.domain.eval.Expectation;
import com.aether.gateway.core.port.EvaluationStorePort;
import com.aether.gateway.registry.EvaluationStoreContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteEvaluationStoreTest extends EvaluationStoreContract {

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);
    private SqliteEvaluationStore store = new SqliteEvaluationStore(database);

    @Override
    protected EvaluationStorePort store() {
        return store;
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void suitesSurviveARestart() {
        var suite = new EvaluationSuite("greeting", List.of(new EvalCase("c", Map.of(), Expectation.of("exact", "x"))), true);
        store.saveSuite(suite);

        database.close();
        database = LiteSchema.open(dataDir);
        store = new SqliteEvaluationStore(database);

        assertThat(store.findSuite("greeting")).contains(suite);
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-evaluations");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
