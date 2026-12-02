package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.port.BudgetAlertDedupePort;
import com.aether.gateway.quota.BudgetAlertDedupeContract;
import com.aether.gateway.sqlite.LiteSchema;
import com.aether.gateway.sqlite.SqliteDatabase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteBudgetAlertDedupeTest extends BudgetAlertDedupeContract {

    private static final YearMonth NOVEMBER = YearMonth.of(2026, 11);

    private final Path dataDir = tempDir();
    private SqliteDatabase database = LiteSchema.open(dataDir);

    @Override
    protected BudgetAlertDedupePort dedupe() {
        return new SqliteBudgetAlertDedupe(database);
    }

    @AfterEach
    void closeDatabase() {
        database.close();
    }

    @Test
    void anAlertFiredBeforeARestartIsNotFiredAgainAfterIt() {
        new SqliteBudgetAlertDedupe(database).markFired("key-1", NOVEMBER, "usage-80");

        database.close();
        database = LiteSchema.open(dataDir);

        assertThat(new SqliteBudgetAlertDedupe(database).markFired("key-1", NOVEMBER, "usage-80")).isFalse();
    }

    @Test
    void markersFromMonthsBeforeThePreviousOneArePrunedWhenANewMonthFires() {
        var dedupe = new SqliteBudgetAlertDedupe(database);
        dedupe.markFired("key-1", NOVEMBER.minusMonths(2), "usage-50");
        dedupe.markFired("key-1", NOVEMBER.minusMonths(1), "usage-50");

        dedupe.markFired("key-1", NOVEMBER, "usage-50");

        assertThat(storedMonths()).isEqualTo(2);
    }

    private int storedMonths() {
        return database.read(c -> {
            try (ResultSet rs = c.createStatement().executeQuery("SELECT count(DISTINCT month) FROM budget_alert_fired")) {
                rs.next();
                return rs.getInt(1);
            }
        });
    }

    private static Path tempDir() {
        try {
            return Files.createTempDirectory("aether-sqlite-alerts");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
