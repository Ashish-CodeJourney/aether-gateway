package com.aether.gateway.core.domain.anomaly;

import com.aether.gateway.core.port.SpendAnomalyNotifierPort;
import com.aether.gateway.quota.inmemory.InMemorySpendAnomalyStore;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SpendAnomalyMonitorTest {

    private static final String KEY = "6a2f4c1e-0000-4000-8000-000000000116";
    private static final Instant START = Instant.parse("2026-12-01T00:00:00Z");

    private record Fixture(SpendAnomalyMonitor monitor, InMemorySpendAnomalyStore store, List<SpendAnomaly> alerts, AtomicReference<Instant> now) {
        void watch(AnomalyAction action) {
            store.configure(KEY, new SpendAnomalySettings(action, new BigDecimal("3"), new BigDecimal("1.00")));
        }

        void at(Duration offset) {
            now.set(START.plus(offset));
        }

        void spend(String usd) {
            monitor.record(KEY, new BigDecimal(usd));
        }
    }

    private static Fixture fixture(AnomalyAction action) {
        Fixture f = unwatched();
        f.watch(action);
        return f;
    }

    private static Fixture unwatched() {
        var store = new InMemorySpendAnomalyStore();
        List<SpendAnomaly> alerts = new ArrayList<>();
        SpendAnomalyNotifierPort notifier = anomaly -> alerts.add(anomaly);
        var now = new AtomicReference<>(START);
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        var monitor = new SpendAnomalyMonitor(store, notifier, clock, Duration.ofMinutes(5), Duration.ofHours(1));
        return new Fixture(monitor, store, alerts, now);
    }

    @Test
    void spendBelowTheFloorNeverAlerts() {
        Fixture f = fixture(AnomalyAction.ALERT);

        f.spend("0.40");
        f.spend("0.40");

        assertThat(f.alerts()).isEmpty();
    }

    @Test
    void aSpikeOverTheFloorWithNoBaselineFiresOneAlert() {
        Fixture f = fixture(AnomalyAction.ALERT);

        f.spend("0.60");
        f.spend("0.60");
        f.spend("0.60");

        assertThat(f.alerts()).singleElement().satisfies(alert -> {
            assertThat(alert.keyId()).isEqualTo(KEY);
            assertThat(alert.action()).isEqualTo(AnomalyAction.ALERT);
            assertThat(alert.windowSpendUsd()).isEqualByComparingTo("1.20");
        });
        assertThat(f.monitor().isPaused(KEY)).isFalse();
    }

    @Test
    void spendInLineWithTheBaselineDoesNotAlert() {
        Fixture f = unwatched();
        for (int minute = 0; minute < 60; minute++) {
            f.at(Duration.ofMinutes(minute));
            f.spend("1.00");
        }
        f.watch(AnomalyAction.ALERT);
        f.at(Duration.ofMinutes(62));
        f.spend("1.00");
        f.spend("1.00");

        assertThat(f.alerts()).isEmpty();
    }

    @Test
    void spendFarAboveTheBaselineAlerts() {
        Fixture f = unwatched();
        for (int minute = 0; minute < 60; minute++) {
            f.at(Duration.ofMinutes(minute));
            f.spend("0.01");
        }
        f.watch(AnomalyAction.ALERT);
        f.at(Duration.ofMinutes(66));
        f.spend("1.00");
        f.spend("1.00");

        assertThat(f.alerts()).hasSize(1);
        assertThat(f.alerts().getFirst().baselineSpendUsd()).isGreaterThan(BigDecimal.ZERO);
    }

    @Test
    void blockModePausesTheKeyUntilAnOperatorUnpausesIt() {
        Fixture f = fixture(AnomalyAction.BLOCK);

        f.spend("2.00");

        assertThat(f.alerts()).hasSize(1);
        assertThat(f.monitor().isPaused(KEY)).isTrue();

        f.at(Duration.ofSeconds(30));
        f.monitor().unpause(KEY);

        assertThat(f.monitor().isPaused(KEY)).isFalse();
        f.at(Duration.ofSeconds(40));
        f.spend("0.10");
        assertThat(f.monitor().isPaused(KEY)).isFalse();
        assertThat(f.alerts()).hasSize(1);
    }

    @Test
    void anOngoingSpikeAlertsAtMostOncePerWindow() {
        Fixture f = fixture(AnomalyAction.ALERT);

        f.spend("2.00");
        f.at(Duration.ofSeconds(20));
        f.spend("2.00");
        f.at(Duration.ofMinutes(5).plusSeconds(30));
        f.spend("2.00");

        assertThat(f.alerts()).hasSize(2);
        assertThat(f.store().find(KEY)).hasValueSatisfying(state -> assertThat(state.alertCount()).isEqualTo(2));
    }

    @Test
    void aKeyWithoutAnomalySettingsIsNeverWatched() {
        Fixture f = fixture(AnomalyAction.BLOCK);
        String other = "6a2f4c1e-0000-4000-8000-000000000999";

        f.monitor().record(other, new BigDecimal("50"));

        assertThat(f.alerts()).isEmpty();
        assertThat(f.monitor().isPaused(other)).isFalse();
    }

    @Test
    void settingsRejectAMultiplierNotAboveOneOrANegativeFloor() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new SpendAnomalySettings(AnomalyAction.ALERT, BigDecimal.ONE, BigDecimal.ONE));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new SpendAnomalySettings(AnomalyAction.ALERT, new BigDecimal("2"), new BigDecimal("-1")));
        assertThat(AnomalyAction.parse("block")).isEqualTo(AnomalyAction.BLOCK);
        assertThatIllegalArgumentException().isThrownBy(() -> AnomalyAction.parse("nope"));
    }

    @Test
    void replicasSharingOneSpendHistoryShareOneBaseline() {
        var store = new InMemorySpendAnomalyStore();
        store.configure(KEY, new SpendAnomalySettings(AnomalyAction.ALERT, new BigDecimal("3"), new BigDecimal("1.00")));
        List<SpendAnomaly> alerts = new ArrayList<>();
        var history = new InMemorySpendHistory(100, 100);
        Clock clock = Clock.fixed(START, ZoneOffset.UTC);
        var replicaA = new SpendAnomalyMonitor(store, alerts::add, clock, Duration.ofMinutes(5), Duration.ofHours(1), history);
        var replicaB = new SpendAnomalyMonitor(store, alerts::add, clock, Duration.ofMinutes(5), Duration.ofHours(1), history);

        replicaA.record(KEY, new BigDecimal("0.60"));
        replicaB.record(KEY, new BigDecimal("0.60"));

        assertThat(alerts).singleElement().satisfies(alert -> assertThat(alert.windowSpendUsd()).isEqualByComparingTo("1.20"));
    }
}
