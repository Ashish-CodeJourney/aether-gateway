package com.aether.gateway.proxy.config;

import com.aether.gateway.proxy.AetherGatewayApplication;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

class LiteShutdownWritesTheRequestLogTest extends ShutdownWritesTheRequestLogContract {

    @TempDir
    private Path dataDir;

    @Override
    protected ConfigurableApplicationContext start(List<String> settings) {
        return new SpringApplicationBuilder(AetherGatewayApplication.class).profiles("lite")
                .run(Stream.concat(settings.stream(), Stream.of("--AETHER_LITE_DATA_DIR=" + dataDir)).toArray(String[]::new));
    }

    @Override
    protected Map<String, Integer> rowsByEnd() throws SQLException {
        try (Connection file = file(); Statement statement = file.createStatement();
                ResultSet rows = statement.executeQuery("SELECT trim(status || ' ' || coalesce(error_code, '')), count(*) FROM request_log GROUP BY 1")) {
            Map<String, Integer> counts = new HashMap<>();
            while (rows.next()) {
                counts.put(rows.getString(1), rows.getInt(2));
            }
            return counts;
        }
    }

    @Override
    protected long tokensInRows() throws SQLException {
        return number("SELECT sum(input_tokens + output_tokens) FROM request_log");
    }

    @Override
    protected long tokensCharged(String keyId) throws SQLException {
        return number("SELECT sum(used) FROM quota_usage WHERE key_id = '" + keyId + "'");
    }

    private long number(String sql) throws SQLException {
        try (Connection file = file(); Statement statement = file.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
            return rows.getLong(1);
        }
    }

    private Connection file() throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + dataDir.resolve(SqliteDatabase.FILE_NAME));
    }
}
