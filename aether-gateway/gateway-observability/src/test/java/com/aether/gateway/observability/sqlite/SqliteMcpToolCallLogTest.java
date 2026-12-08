package com.aether.gateway.observability.sqlite;

import com.aether.gateway.core.port.McpToolCallLogPort;
import com.aether.gateway.observability.McpToolCallLogContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

class SqliteMcpToolCallLogTest extends McpToolCallLogContract {

    private final SqliteDatabase database = open();
    private final SqliteMcpToolCallLog log = new SqliteMcpToolCallLog(database);

    @Override
    protected McpToolCallLogPort log() {
        return log;
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    private static SqliteDatabase open() {
        try {
            return LiteSchema.open(Files.createTempDirectory("aether-sqlite-mcp-calls"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
