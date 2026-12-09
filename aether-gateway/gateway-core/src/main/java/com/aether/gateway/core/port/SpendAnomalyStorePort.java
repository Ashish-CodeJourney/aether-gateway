package com.aether.gateway.core.port;

import com.aether.gateway.core.domain.anomaly.SpendAnomalySettings;
import com.aether.gateway.core.domain.anomaly.SpendAnomalyState;

import java.time.Instant;
import java.util.Optional;

/** Issue #116: per-key spend anomaly settings and pause state; a key with nothing stored is not watched. */
public interface SpendAnomalyStorePort {

    Optional<SpendAnomalyState> find(String keyId);

    /** Stores or replaces the settings, keeping any pause and alert history. */
    void configure(String keyId, SpendAnomalySettings settings);

    void remove(String keyId);

    void recordAlert(String keyId, Instant at, boolean pause);

    void unpause(String keyId, Instant at);
}
