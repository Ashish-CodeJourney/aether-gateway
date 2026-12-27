package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Issue #193: the limits set by the {@code aether.routing.timeouts.*}
 * properties, read the same way by the gateway and by the Spring Boot
 * starter. A property that is not set keeps its default from
 * {@link UpstreamTimeouts#DEFAULTS}; one that cannot be a limit is an
 * error naming the property, so the application does not start on it.
 */
public final class GlobalTimeouts {

    public static final String PROPERTY_PREFIX = "aether.routing.timeouts.";

    private GlobalTimeouts() {
    }

    public static UpstreamTimeouts of(Duration connect, Duration response, Duration firstChunk, Duration streamIdle, Duration request) {
        Map<UpstreamLimit, Duration> configured = new LinkedHashMap<>();
        configured.put(UpstreamLimit.CONNECT, connect);
        configured.put(UpstreamLimit.RESPONSE, response);
        configured.put(UpstreamLimit.FIRST_CHUNK, firstChunk);
        configured.put(UpstreamLimit.STREAM_IDLE, streamIdle);
        configured.put(UpstreamLimit.REQUEST, request);
        configured.values().removeIf(value -> value == null);
        configured.forEach(GlobalTimeouts::requireValid);
        return UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.of(configured));
    }

    /** The property that sets a limit: its routing.yaml name, hyphenated. */
    public static String propertyOf(UpstreamLimit limit) {
        return PROPERTY_PREFIX + limit.key().replaceAll("([a-z])([A-Z])", "$1-$2").toLowerCase(java.util.Locale.ROOT);
    }

    private static void requireValid(UpstreamLimit limit, Duration value) {
        try {
            TimeoutOverrides.of(Map.of(limit, value));
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException(invalid.getMessage().replace("timeouts." + limit.key(), propertyOf(limit)));
        }
    }
}
