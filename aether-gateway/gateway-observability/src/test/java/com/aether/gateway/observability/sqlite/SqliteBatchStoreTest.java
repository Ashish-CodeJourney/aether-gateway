package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.port.BatchStorePort;
import com.aether.gateway.observability.BatchStoreContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

class SqliteBatchStoreTest extends BatchStoreContract {

    private final SqliteDatabase database = open();
    private final SqliteBatchStore store = new SqliteBatchStore(database);

    @Override
    protected BatchStorePort store() {
        return store;
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    private static SqliteDatabase open() {
        try {
            return LiteSchema.open(Files.createTempDirectory("aether-sqlite-batches"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
