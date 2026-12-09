package com.aether.gateway.core.domain.anomaly;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Issue #116: a key is anomalous when its spend over the detection window
 * is at least {@code minSpendUsd} and more than {@code multiplier} times
 * its baseline spend for a window of the same length.
 */
public record SpendAnomalySettings(AnomalyAction action, BigDecimal multiplier, BigDecimal minSpendUsd) {

    public SpendAnomalySettings {
        Objects.requireNonNull(action, "anomaly_action is required");
        Objects.requireNonNull(multiplier, "multiplier is required");
        Objects.requireNonNull(minSpendUsd, "min_spend_usd is required");
        if (multiplier.compareTo(BigDecimal.ONE) <= 0) {
            throw new IllegalArgumentException("multiplier must be greater than 1, got: " + multiplier.toPlainString());
        }
        if (minSpendUsd.signum() < 0) {
            throw new IllegalArgumentException("min_spend_usd must not be negative, got: " + minSpendUsd.toPlainString());
        }
    }
}
