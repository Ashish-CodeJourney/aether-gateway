package com.aether.gateway.core.domain.anomaly;

import com.aether.gateway.core.port.SpendAnomalyNotifierPort;
import com.aether.gateway.core.port.SpendAnomalyStorePort;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/**
 * Issue #116: per-key spend anomaly detection. Every priced request's
 * cost is kept in ten-second buckets for the detection window plus the
 * baseline period. A watched key whose spend over the last window is at
 * least its floor and more than its multiplier times the baseline (the
 * baseline period's spend scaled to one window) fires one alert, and in
 * block mode is paused until an operator unpauses it. At most one alert
 * per key per window; spend before the last unpause is not counted.
 * Spend history is per gateway instance; pause state lives in the store.
 */
public class SpendAnomalyMonitor {

    private static final long BUCKET_SECONDS = 10;

    private final SpendAnomalyStorePort store;
    private final SpendAnomalyNotifierPort notifier;
    private final Clock clock;
    private final Duration window;
    private final Duration baseline;
    private final Map<String, NavigableMap<Long, BigDecimal>> spendByKey = new ConcurrentHashMap<>();

    public SpendAnomalyMonitor(
            SpendAnomalyStorePort store, SpendAnomalyNotifierPort notifier, Clock clock, Duration window, Duration baseline) {
        if (window.isZero() || window.isNegative() || baseline.isZero() || baseline.isNegative()) {
            throw new IllegalArgumentException("spend anomaly window and baseline must be positive");
        }
        this.store = store;
        this.notifier = notifier;
        this.clock = clock;
        this.window = window;
        this.baseline = baseline;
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
        NavigableMap<Long, BigDecimal> buckets = spendByKey.computeIfAbsent(keyId, k -> new ConcurrentSkipListMap<>());
        buckets.merge(bucketOf(now), costUsd, BigDecimal::add);
        buckets.headMap(bucketOf(now.minus(window).minus(baseline)), false).clear();
        store.find(keyId)
                .filter(state -> !state.paused())
                .filter(state -> state.lastAlertAt() == null || !state.lastAlertAt().plus(window).isAfter(now))
                .flatMap(state -> detect(keyId, state, buckets, now))
                .ifPresent(this::raise);
    }

    private Optional<SpendAnomaly> detect(String keyId, SpendAnomalyState state, NavigableMap<Long, BigDecimal> buckets, Instant now) {
        Instant windowStart = now.minus(window);
        long fromBucket = state.resumedAt() != null && state.resumedAt().isAfter(windowStart)
                ? bucketOf(state.resumedAt()) + 1 : bucketOf(windowStart) + 1;
        BigDecimal windowSpend = sum(buckets.tailMap(fromBucket, true));
        BigDecimal baselineSpend = sum(buckets.subMap(bucketOf(windowStart.minus(baseline)), false, bucketOf(windowStart), true))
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

    private static BigDecimal sum(Map<Long, BigDecimal> buckets) {
        return buckets.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static long bucketOf(Instant at) {
        return Math.floorDiv(at.getEpochSecond(), BUCKET_SECONDS);
    }
}
