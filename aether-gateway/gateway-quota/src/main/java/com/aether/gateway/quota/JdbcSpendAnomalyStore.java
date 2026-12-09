package com.aether.gateway.quota;

import com.aether.gateway.core.domain.anomaly.AnomalyAction;
import com.aether.gateway.core.domain.anomaly.SpendAnomalySettings;
import com.aether.gateway.core.domain.anomaly.SpendAnomalyState;
import com.aether.gateway.core.port.SpendAnomalyStorePort;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public class JdbcSpendAnomalyStore implements SpendAnomalyStorePort {

    private final JdbcClient jdbcClient;

    public JdbcSpendAnomalyStore(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    @Override
    public Optional<SpendAnomalyState> find(String keyId) {
        return jdbcClient.sql("""
                        SELECT anomaly_action, multiplier, min_spend_usd, paused_at, resumed_at, alert_count, last_alert_at
                        FROM api_key_spend_anomaly WHERE api_key_id = :keyId
                        """)
                .param("keyId", UUID.fromString(keyId))
                .query((rs, row) -> state(rs))
                .optional();
    }

    @Override
    public void configure(String keyId, SpendAnomalySettings settings) {
        jdbcClient.sql("""
                        INSERT INTO api_key_spend_anomaly (api_key_id, anomaly_action, multiplier, min_spend_usd)
                        VALUES (:keyId, :action, :multiplier, :minSpend)
                        ON CONFLICT (api_key_id) DO UPDATE SET
                            anomaly_action = EXCLUDED.anomaly_action,
                            multiplier = EXCLUDED.multiplier,
                            min_spend_usd = EXCLUDED.min_spend_usd
                        """)
                .param("keyId", UUID.fromString(keyId))
                .param("action", settings.action().wireName())
                .param("multiplier", settings.multiplier())
                .param("minSpend", settings.minSpendUsd())
                .update();
    }

    @Override
    public void remove(String keyId) {
        jdbcClient.sql("DELETE FROM api_key_spend_anomaly WHERE api_key_id = :keyId").param("keyId", UUID.fromString(keyId)).update();
    }

    @Override
    public void recordAlert(String keyId, Instant at, boolean pause) {
        jdbcClient.sql("""
                        UPDATE api_key_spend_anomaly
                        SET alert_count = alert_count + 1,
                            last_alert_at = :at,
                            paused_at = CASE WHEN :pause THEN :at ELSE paused_at END
                        WHERE api_key_id = :keyId
                        """)
                .param("keyId", UUID.fromString(keyId))
                .param("at", Timestamp.from(at))
                .param("pause", pause)
                .update();
    }

    @Override
    public void unpause(String keyId, Instant at) {
        jdbcClient.sql("UPDATE api_key_spend_anomaly SET paused_at = NULL, resumed_at = :at WHERE api_key_id = :keyId")
                .param("keyId", UUID.fromString(keyId))
                .param("at", Timestamp.from(at))
                .update();
    }

    private static SpendAnomalyState state(ResultSet rs) throws SQLException {
        return new SpendAnomalyState(
                new SpendAnomalySettings(AnomalyAction.parse(rs.getString("anomaly_action")),
                        rs.getBigDecimal("multiplier"), rs.getBigDecimal("min_spend_usd")),
                instant(rs.getTimestamp("paused_at")), instant(rs.getTimestamp("resumed_at")),
                rs.getInt("alert_count"), instant(rs.getTimestamp("last_alert_at")));
    }

    private static Instant instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant();
    }
}
