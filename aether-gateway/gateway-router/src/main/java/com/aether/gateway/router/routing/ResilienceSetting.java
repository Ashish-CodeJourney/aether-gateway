package com.aether.gateway.router.routing;

import java.time.Duration;

/**
 * The properties that set how a provider is retried, when its circuit
 * breaker opens, how many calls it may have at once and how long a wait it
 * asks for is honoured: one name, one default and one range each, for the
 * gateway and the Spring Boot starter alike.
 */
public enum ResilienceSetting {

    RETRIES_PER_PROVIDER("retries.per-provider", "1", 0, 10),
    BACKOFF_BASE("retries.backoff-base", "30ms", true),
    BACKOFF_MAX("retries.backoff-max", "2s", true),
    BREAKER_WINDOW("circuit-breaker.window", "5", 1, 10_000),
    BREAKER_MINIMUM_CALLS("circuit-breaker.minimum-calls", "3", 1, 10_000),
    BREAKER_FAILURE_RATE("circuit-breaker.failure-rate", "50", 1, 100),
    BREAKER_OPEN_TIME("circuit-breaker.open-time", "5s", false),
    BREAKER_HALF_OPEN_CALLS("circuit-breaker.half-open-calls", "2", 1, 10_000),
    MAX_CONCURRENT_CALLS("bulkhead.max-concurrent-calls", "50", 1, 100_000),
    RETRY_AFTER_MAX_WAIT("retry-after.max-wait", "10s", true);

    /** The breaker and the backoff count in milliseconds; anything less would be read as no time at all. */
    private static final Duration SHORTEST = Duration.ofMillis(1);
    private static final Duration LONGEST = Duration.ofHours(1);

    private final String property;
    private final String defaultValue;
    private final int least;
    private final int most;
    private final boolean mayBeZero;

    ResilienceSetting(String name, String defaultValue, int least, int most) {
        this(name, defaultValue, least, most, least == 0);
    }

    ResilienceSetting(String name, String defaultValue, boolean mayBeZero) {
        this(name, defaultValue, 0, 0, mayBeZero);
    }

    ResilienceSetting(String name, String defaultValue, int least, int most, boolean mayBeZero) {
        this.property = "aether.routing." + name;
        this.defaultValue = defaultValue;
        this.least = least;
        this.most = most;
        this.mayBeZero = mayBeZero;
    }

    public String property() {
        return property;
    }

    /** As it would be written in a file. */
    public String defaultValue() {
        return defaultValue;
    }

    int number(String written) {
        String text = textOf(written);
        if (!text.matches("-?\\d{1,9}")) {
            throw outsideTheRange(text);
        }
        return requireValid(Integer.parseInt(text));
    }

    Duration duration(String written) {
        return requireValid(TimeoutsYaml.duration(property, textOf(written)));
    }

    int requireValid(int value) {
        if (value < least || value > most) {
            throw outsideTheRange(String.valueOf(value));
        }
        return value;
    }

    Duration requireValid(Duration value) {
        if (value.isZero() && mayBeZero) {
            return value;
        }
        if (value.compareTo(SHORTEST) < 0 || value.compareTo(LONGEST) > 0) {
            throw new RoutingConfigurationException(property + " must be " + (mayBeZero ? "0s, or " : "")
                    + "from 1ms to 1h, but is " + readable(value));
        }
        return value;
    }

    static String readable(Duration value) {
        return value.toString().substring(2).toLowerCase(java.util.Locale.ROOT);
    }

    private String textOf(String written) {
        return written == null || written.isBlank() ? defaultValue : written.trim();
    }

    private RoutingConfigurationException outsideTheRange(String written) {
        return new RoutingConfigurationException(property + " must be a whole number from " + least + " to " + most
                + ", but is '" + written + "'");
    }
}
