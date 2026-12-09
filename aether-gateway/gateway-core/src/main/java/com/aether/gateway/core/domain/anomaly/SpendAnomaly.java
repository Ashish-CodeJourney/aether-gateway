package com.aether.gateway.core.domain.anomaly;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

/** Issue #116: one detected spend spike, as delivered to the alert channel. */
public record SpendAnomaly(
        String keyId, AnomalyAction action, BigDecimal windowSpendUsd, BigDecimal baselineSpendUsd,
        BigDecimal multiplier, Duration window, Instant detectedAt) {
}
