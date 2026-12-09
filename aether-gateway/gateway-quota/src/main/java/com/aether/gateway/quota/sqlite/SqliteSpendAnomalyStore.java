package com.aether.gateway.quota.sqlite;

import com.aether.gateway.core.domain.anomaly.AnomalyAction;
import com.aether.gateway.core.domain.anomaly.SpendAnomalySettings;
import com.aether.gateway.core.domain.anomaly.SpendAnomalyState;
import com.aether.gateway.core.port.SpendAnomalyStorePort;
import com.aether.gateway.sqlite.SqliteDatabase;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Optional;

public class SqliteSpendAnomalyStore implements SpendAnomalyStorePort {

    private final SqliteDatabase database;

    public SqliteSpendAnomalyStore(SqliteDatabase database) {
        this.database = database;
    }

    @Override
    public Optional<SpendAnomalyState> find(String keyId) {
        return database.read(c -> {
            try (PreparedStatement select = c.prepareStatement("""
                    SELECT anomaly_action, multiplier, min_spend_usd, paused_at, resumed_at, alert_count, last_alert_at
                    FROM api_key_spend_anomaly WHERE api_key_id = ?
                    """)) {
                select.setString(1, keyId);
                try (ResultSet rs = select.executeQuery()) {
                    if (!rs.next()) {
                        return Optional.<SpendAnomalyState>empty();
                    }
                    return Optional.of(new SpendAnomalyState(
                            new SpendAnomalySettings(AnomalyAction.parse(rs.getString("anomaly_action")),
                                    new BigDecimal(rs.getString("multiplier")), new BigDecimal(rs.getString("min_spend_usd"))),
                            instant(rs.getString("paused_at")), instant(rs.getString("resumed_at")),
                            rs.getInt("alert_count"), instant(rs.getString("last_alert_at"))));
                }
            }
        });
    }

    @Override
    public void configure(String keyId, SpendAnomalySettings settings) {
        database.write(c -> {
            try (PreparedStatement upsert = c.prepareStatement("""
                    INSERT INTO api_key_spend_anomaly (api_key_id, anomaly_action, multiplier, min_spend_usd, alert_count)
                    VALUES (?, ?, ?, ?, 0)
                    ON CONFLICT (api_key_id) DO UPDATE SET
                        anomaly_action = excluded.anomaly_action,
                        multiplier = excluded.multiplier,
                        min_spend_usd = excluded.min_spend_usd
                    """)) {
                upsert.setString(1, keyId);
                upsert.setString(2, settings.action().wireName());
                upsert.setString(3, settings.multiplier().toPlainString());
                upsert.setString(4, settings.minSpendUsd().toPlainString());
                upsert.executeUpdate();
            }
            return null;
        });
    }

    @Override
    public void remove(String keyId) {
        update("DELETE FROM api_key_spend_anomaly WHERE api_key_id = ?", keyId);
    }

    @Override
    public void recordAlert(String keyId, Instant at, boolean pause) {
        String sql = pause
                ? "UPDATE api_key_spend_anomaly SET alert_count = alert_count + 1, last_alert_at = ?, paused_at = ? WHERE api_key_id = ?"
                : "UPDATE api_key_spend_anomaly SET alert_count = alert_count + 1, last_alert_at = ? WHERE api_key_id = ?";
        if (pause) {
            update(sql, at.toString(), at.toString(), keyId);
        } else {
            update(sql, at.toString(), keyId);
        }
    }

    @Override
    public void unpause(String keyId, Instant at) {
        update("UPDATE api_key_spend_anomaly SET paused_at = NULL, resumed_at = ? WHERE api_key_id = ?", at.toString(), keyId);
    }

    private void update(String sql, String... params) {
        database.write(c -> {
            try (PreparedStatement statement = c.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    statement.setString(i + 1, params[i]);
                }
                statement.executeUpdate();
            }
            return null;
        });
    }

    private static Instant instant(String value) {
        return value == null ? null : Instant.parse(value);
    }
}
