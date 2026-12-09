package com.aether.gateway.quota;

import com.aether.gateway.core.domain.anomaly.AnomalyAction;
import com.aether.gateway.core.domain.anomaly.SpendAnomalySettings;
import com.aether.gateway.core.port.SpendAnomalyStorePort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class SpendAnomalyStoreContract {

    private static final SpendAnomalySettings BLOCK = new SpendAnomalySettings(AnomalyAction.BLOCK, new BigDecimal("4"), new BigDecimal("2.5"));
    private static final Instant ALERTED = Instant.parse("2026-12-01T10:00:00Z");

    protected abstract SpendAnomalyStorePort store();

    protected abstract String existingKeyId();

    @Test
    void aKeyWithNoSettingsIsNotWatched() {
        assertThat(store().find(existingKeyId())).isEmpty();
    }

    @Test
    void storedSettingsAreReturnedUnpaused() {
        String keyId = existingKeyId();

        store().configure(keyId, BLOCK);

        assertThat(store().find(keyId)).hasValueSatisfying(state -> {
            assertThat(state.settings().action()).isEqualTo(AnomalyAction.BLOCK);
            assertThat(state.settings().multiplier()).isEqualByComparingTo("4");
            assertThat(state.settings().minSpendUsd()).isEqualByComparingTo("2.5");
            assertThat(state.paused()).isFalse();
            assertThat(state.alertCount()).isZero();
        });
    }

    @Test
    void anAlertInBlockModePausesTheKeyAndReconfiguringKeepsThePause() {
        String keyId = existingKeyId();
        store().configure(keyId, BLOCK);

        store().recordAlert(keyId, ALERTED, true);
        store().configure(keyId, new SpendAnomalySettings(AnomalyAction.ALERT, new BigDecimal("3"), BigDecimal.ONE));

        assertThat(store().find(keyId)).hasValueSatisfying(state -> {
            assertThat(state.paused()).isTrue();
            assertThat(state.pausedAt()).isEqualTo(ALERTED);
            assertThat(state.lastAlertAt()).isEqualTo(ALERTED);
            assertThat(state.alertCount()).isEqualTo(1);
            assertThat(state.settings().action()).isEqualTo(AnomalyAction.ALERT);
        });
    }

    @Test
    void unpausingClearsThePauseAndRemembersWhen() {
        String keyId = existingKeyId();
        store().configure(keyId, BLOCK);
        store().recordAlert(keyId, ALERTED, true);

        store().unpause(keyId, ALERTED.plusSeconds(60));

        assertThat(store().find(keyId)).hasValueSatisfying(state -> {
            assertThat(state.paused()).isFalse();
            assertThat(state.resumedAt()).isEqualTo(ALERTED.plusSeconds(60));
        });
    }

    @Test
    void anAlertOnlyAlertDoesNotPause() {
        String keyId = existingKeyId();
        store().configure(keyId, BLOCK);

        store().recordAlert(keyId, ALERTED, false);

        assertThat(store().find(keyId)).hasValueSatisfying(state -> assertThat(state.paused()).isFalse());
    }

    @Test
    void removingStopsWatchingTheKey() {
        String keyId = existingKeyId();
        store().configure(keyId, BLOCK);

        store().remove(keyId);

        assertThat(store().find(keyId)).isEmpty();
    }
}
