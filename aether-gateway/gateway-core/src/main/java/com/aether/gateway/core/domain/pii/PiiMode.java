package com.aether.gateway.core.domain.pii;

import java.util.Locale;

public enum PiiMode {
    OFF,
    REDACT,
    MASK,
    BLOCK;

    public static PiiMode parse(String raw) {
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("pii mode must be one of: off, redact, mask, block (got '" + raw + "')", e);
        }
    }

    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
