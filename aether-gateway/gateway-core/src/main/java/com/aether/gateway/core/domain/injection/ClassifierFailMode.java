package com.aether.gateway.core.domain.injection;

import java.util.Locale;

/** Issue #31: what screening does when the classifier overruns its budget or errors. */
public enum ClassifierFailMode {
    OPEN,
    CLOSED;

    public static ClassifierFailMode parse(String raw) {
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("tool-result classifier fail-mode must be one of: open, closed (got '" + raw + "')", e);
        }
    }
}
