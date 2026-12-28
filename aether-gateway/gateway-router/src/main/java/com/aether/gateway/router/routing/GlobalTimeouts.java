package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The limits set by the {@code aether.routing.timeouts.*} properties,
 * read the same way by the gateway and by the Spring Boot starter, and
 * written the way a {@code timeouts:} block in routing.yaml writes them:
 * a number with a unit ({@code 400ms}, {@code 30s}, {@code 2m},
 * {@code 1h}) or an ISO-8601 duration. A property that is not set, or is
 * blank, keeps its default from {@link UpstreamTimeouts#DEFAULTS}; one
 * that cannot be a limit, a number without a unit included, is an error
 * naming the property, so the application does not start on it.
 */
public final class GlobalTimeouts {

    public static final String PROPERTY_PREFIX = "aether.routing.timeouts.";

    private GlobalTimeouts() {
    }

    /** The limits in force, from the values of the six properties as they are written. */
    public static UpstreamTimeouts of(String connect, String response, String firstChunk, String streamIdle, String request,
                                      String batchTransfer) {
        Map<UpstreamLimit, String> written = new LinkedHashMap<>();
        written.put(UpstreamLimit.CONNECT, connect);
        written.put(UpstreamLimit.RESPONSE, response);
        written.put(UpstreamLimit.FIRST_CHUNK, firstChunk);
        written.put(UpstreamLimit.STREAM_IDLE, streamIdle);
        written.put(UpstreamLimit.REQUEST, request);
        written.put(UpstreamLimit.BATCH_TRANSFER, batchTransfer);
        written.values().removeIf(value -> value == null || value.isBlank());
        Map<UpstreamLimit, Duration> configured = new LinkedHashMap<>();
        written.forEach((limit, value) -> configured.put(limit, TimeoutsYaml.duration(propertyOf(limit), value)));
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
