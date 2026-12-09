package com.aether.gateway.core.domain.anomaly;

import com.aether.gateway.core.port.SpendAnomalyNotifierPort;
import com.aether.gateway.core.port.SpendAnomalyStorePort;
import com.aether.gateway.core.port.SpendHistoryPort;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Issue #116: per-key spend anomaly detection. Every priced request's
 * cost is kept in ten-second buckets for the detection window plus the
 * baseline period. A watched key whose spend over the last window is at
 * least its floor and more than its multiplier times the baseline (the
 * baseline period's spend scaled to one window) fires one alert, and in
 * block mode is paused until an operator unpauses it. At most one alert
 * per key per window; spend before the last unpause is not counted.
 * Spend history is behind {@link SpendHistoryPort} (Redis in full mode,
 * shared by every replica; in memory in lite mode); pause state lives in the store.
 */
public class SpendAnomalyMonitor {

    private static final long BUCKET_SECONDS = 10;

    private final SpendAnomalyStorePort store;
    private final SpendAnomalyNotifierPort notifier;
    private final Clock clock;
    private final Duration window;
    private final Duration baseline;
    private final SpendHistoryPort history;

    /** Lite mode: history kept in this instance only. */
    public SpendAnomalyMonitor(
            SpendAnomalyStorePort store, SpendAnomalyNotifierPort notifier, Clock clock, Duration window, Duration baseline) {
        this(store, notifier, clock, window, baseline,
                new InMemorySpendHistory(fineRetention(window), coarseRetention(window, baseline)));
    }

    public SpendAnomalyMonitor(
            SpendAnomalyStorePort store, SpendAnomalyNotifierPort notifier, Clock clock, Duration window, Duration baseline,
            SpendHistoryPort history) {
        if (window.isZero() || window.isNegative() || baseline.isZero() || baseline.isNegative()) {
            throw new IllegalArgumentException("spend anomaly window and baseline must be positive");
        }
        this.store = store;
        this.notifier = notifier;
        this.clock = clock;
        this.window = window;
        this.baseline = baseline;
        this.history = history;
    }

    /** Fine buckets a history must keep to cover one window. */
    public static long fineRetention(Duration window) {
        return window.toSeconds() / BUCKET_SECONDS + 2;
    }

    /** Coarse buckets a history must keep to cover one window plus the baseline period. */
    public static long coarseRetention(Duration window, Duration baseline) {
        return (window.toSeconds() + baseline.toSeconds()) / (BUCKET_SECONDS * SpendHistoryPort.COARSE_FACTOR) + 2;
    }

    public static Duration bucketWidth() {
        return Duration.ofSeconds(BUCKET_SECONDS);
    }

    public boolean isPaused(String keyId) {
        return store.find(keyId).map(SpendAnomalyState::paused).orElse(false);
    }

    public void unpause(String keyId) {
        store.unpause(keyId, clock.instant());
    }

    public Duration window() {
        return window;
    }

    public void record(String keyId, BigDecimal costUsd) {
        if (costUsd == null || costUsd.signum() <= 0) {
            return;
        }
        Instant now = clock.instant();
        history.add(keyId, bucketOf(now), costUsd);
        store.find(keyId)
                .filter(state -> !state.paused())
                .filter(state -> state.lastAlertAt() == null || !state.lastAlertAt().plus(window).isAfter(now))
                .flatMap(state -> detect(keyId, state, now))
                .ifPresent(this::raise);
    }

    private Optional<SpendAnomaly> detect(String keyId, SpendAnomalyState state, Instant now) {
        Instant windowStart = now.minus(window);
        long fromBucket = state.resumedAt() != null && state.resumedAt().isAfter(windowStart)
                ? bucketOf(state.resumedAt()) + 1 : bucketOf(windowStart) + 1;
        BigDecimal windowSpend = history.sum(keyId, fromBucket, bucketOf(now));
        BigDecimal baselineSpend = history.sumCoarse(keyId,
                        coarseOf(bucketOf(windowStart.minus(baseline))) + 1, coarseOf(bucketOf(windowStart)) - 1)
                .multiply(BigDecimal.valueOf(window.toSeconds()))
                .divide(BigDecimal.valueOf(baseline.toSeconds()), 8, RoundingMode.HALF_UP);
        SpendAnomalySettings settings = state.settings();
        boolean spike = windowSpend.compareTo(settings.minSpendUsd()) >= 0
                && windowSpend.compareTo(baselineSpend.multiply(settings.multiplier())) > 0;
        return spike
                ? Optional.of(new SpendAnomaly(keyId, settings.action(), windowSpend, baselineSpend, settings.multiplier(), window, now))
                : Optional.empty();
    }

    private void raise(SpendAnomaly anomaly) {
        store.recordAlert(anomaly.keyId(), anomaly.detectedAt(), anomaly.action() == AnomalyAction.BLOCK);
        notifier.deliver(anomaly);
    }

    private static long coarseOf(long bucket) {
        return Math.floorDiv(bucket, SpendHistoryPort.COARSE_FACTOR);
    }

    private static long bucketOf(Instant at) {
        return Math.floorDiv(at.getEpochSecond(), BUCKET_SECONDS);
    }
}
