package com.aether.gateway.core.domain.canary;

import java.util.Locale;

/** Issue #114: what a route does when a response reveals its per-request canary marker. */
public enum CanaryMode {
    OFF,
    FLAG,
    BLOCK;

    public static CanaryMode parse(String raw) {
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("canary must be one of: off, flag, block (got '" + raw + "')", e);
        }
    }

    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
