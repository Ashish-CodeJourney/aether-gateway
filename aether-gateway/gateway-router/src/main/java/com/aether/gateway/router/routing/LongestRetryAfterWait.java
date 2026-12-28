package com.aether.gateway.router.routing;

import java.time.Duration;

/**
 * The {@code aether.routing.retry-after.max-wait} setting, read the same
 * way by the gateway and by the Spring Boot starter and written as the
 * timeout settings are: a number with a unit or an ISO-8601 duration,
 * from zero to an hour. It is the
 * longest wait a provider may ask for and have it honoured.
 */
public final class LongestRetryAfterWait {

    public static final String PROPERTY = "aether.routing.retry-after.max-wait";

    public static final Duration DEFAULT = Duration.ofSeconds(10);

    private static final Duration LONGEST = Duration.ofHours(1);

    private LongestRetryAfterWait() {
    }

    /** The wait in force, from the value of the property as it is written; the default when it is null or blank. */
    public static Duration of(String written) {
        if (written == null || written.isBlank()) {
            return DEFAULT;
        }
        Duration wait = TimeoutsYaml.duration(PROPERTY, written, "from 0s to 1h");
        if (wait.isNegative() || wait.compareTo(LONGEST) > 0) {
            throw new IllegalArgumentException(PROPERTY + " must be from 0s to 1h, but is " + written);
        }
        return wait;
    }
}
