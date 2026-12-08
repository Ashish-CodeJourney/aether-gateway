package com.aether.gateway.core.domain.tiering;

import java.util.Locale;
import java.util.Optional;

/** Issue #28: the two cost tiers a tiered route chooses between. */
public enum Tier {
    CHEAP,
    STRONG;

    public String label() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Parses {@code X-Aether-Tier}; absent means no override, an unknown value is a client error. */
    public static Optional<Tier> fromHeader(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "cheap" -> Optional.of(CHEAP);
            case "strong" -> Optional.of(STRONG);
            default -> throw new IllegalArgumentException("X-Aether-Tier must be 'cheap' or 'strong' (got '" + value + "')");
        };
    }
}
