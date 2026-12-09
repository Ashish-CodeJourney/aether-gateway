package com.aether.gateway.core.domain.injection;

import java.util.Locale;

public enum InjectionMode {
    OFF,
    FLAG,
    STRIP,
    BLOCK;

    public static InjectionMode parse(String raw) {
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("tool-result screening mode must be one of: off, flag, strip, block (got '" + raw + "')", e);
        }
    }

    public String wireName() {
        return name().toLowerCase(Locale.ROOT);
    }
}
