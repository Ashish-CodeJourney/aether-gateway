package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.port.BudgetAlertDedupePort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.sql.PreparedStatement;
import java.time.YearMonth;

public class SqliteBudgetAlertDedupe implements BudgetAlertDedupePort {

    private final SqliteDatabase database;

    public SqliteBudgetAlertDedupe(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public boolean markFired(String keyId, YearMonth month, String alertId) {
        return database.write(c -> {
            try (PreparedStatement prune = c.prepareStatement("DELETE FROM budget_alert_fired WHERE month < ?")) {
                prune.setString(1, month.minusMonths(1).toString());
                prune.executeUpdate();
            }
            try (PreparedStatement insert = c.prepareStatement(
                    "INSERT OR IGNORE INTO budget_alert_fired (month, key_id, alert_id) VALUES (?, ?, ?)")) {
                insert.setString(1, month.toString());
                insert.setString(2, keyId);
                insert.setString(3, alertId);
                return insert.executeUpdate() == 1;
            }
        });
    }

    @Override
    public void release(String keyId, YearMonth month, String alertId) {
        database.write(c -> {
            try (PreparedStatement delete = c.prepareStatement(
                    "DELETE FROM budget_alert_fired WHERE month = ? AND key_id = ? AND alert_id = ?")) {
                delete.setString(1, month.toString());
                delete.setString(2, keyId);
                delete.setString(3, alertId);
                return delete.executeUpdate();
            }
        });
    }
}
