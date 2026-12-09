package com.aether.gateway.core.domain.anomaly;

import java.time.Instant;

/** Issue #116: a key's anomaly settings and what detection has done to it so far; {@code pausedAt} is null unless paused. */
public record SpendAnomalyState(
        SpendAnomalySettings settings, Instant pausedAt, Instant resumedAt, int alertCount, Instant lastAlertAt) {

    public static SpendAnomalyState of(SpendAnomalySettings settings) {
        return new SpendAnomalyState(settings, null, null, 0, null);
    }

    public boolean paused() {
        return pausedAt != null;
    }

    public SpendAnomalyState withSettings(SpendAnomalySettings replacement) {
        return new SpendAnomalyState(replacement, pausedAt, resumedAt, alertCount, lastAlertAt);
    }

    public SpendAnomalyState alerted(java.time.Instant at, boolean pause) {
        return new SpendAnomalyState(settings, pause ? at : pausedAt, resumedAt, alertCount + 1, at);
    }

    public SpendAnomalyState unpaused(java.time.Instant at) {
        return new SpendAnomalyState(settings, null, at, alertCount, lastAlertAt);
    }
}
