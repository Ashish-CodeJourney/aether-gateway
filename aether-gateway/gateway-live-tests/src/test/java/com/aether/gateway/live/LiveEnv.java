package com.aether.gateway.live;

import java.util.Map;
import java.util.Optional;

/** The environment the suite is driven by. A blank value is the same as an unset one, which is how GitHub passes an absent secret. */
record LiveEnv(Map<String, String> values) {

    static final String PREFIX = "AETHER_LIVE_";

    LiveEnv {
        values = Map.copyOf(values);
    }

    static LiveEnv of(Map<String, String> values) {
        return new LiveEnv(values);
    }

    Optional<String> get(String name) {
        return Optional.ofNullable(values.get(name)).filter(value -> !value.isBlank());
    }

    String get(String name, String fallback) {
        return get(name).orElse(fallback);
    }

    boolean enabled(String name) {
        return get(name).map(String::strip).filter(value -> value.equals("1") || value.equalsIgnoreCase("true")).isPresent();
    }
}
