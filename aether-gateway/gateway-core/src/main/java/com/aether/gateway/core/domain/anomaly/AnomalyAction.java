package com.aether.gateway.core.domain.anomaly;

import java.util.Arrays;
import java.util.Locale;

/** Issue #116: what happens when a key's spend spikes; {@code alert} only notifies, {@code block} also pauses the key. */
public enum AnomalyAction {
    ALERT,
    BLOCK;

    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static AnomalyAction parse(String value) {
        return Arrays.stream(values())
                .filter(action -> action.wireName().equalsIgnoreCase(value == null ? "" : value.trim()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("anomaly_action must be alert or block, got: " + value));
    }
}
