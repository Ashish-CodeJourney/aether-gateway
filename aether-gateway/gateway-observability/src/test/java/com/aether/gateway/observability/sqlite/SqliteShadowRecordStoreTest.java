package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.port.ShadowRecordPort;
import com.aether.gateway.observability.ShadowRecordContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

class SqliteShadowRecordStoreTest extends ShadowRecordContract {

    private final SqliteDatabase database = open();
    private final SqliteShadowRecordStore store = new SqliteShadowRecordStore(database);

    @Override
    protected ShadowRecordPort store() {
        return store;
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    private static SqliteDatabase open() {
        try {
            return LiteSchema.open(Files.createTempDirectory("aether-sqlite-shadow"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
