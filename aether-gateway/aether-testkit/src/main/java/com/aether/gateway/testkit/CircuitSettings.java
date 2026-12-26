package com.aether.gateway.testkit;

import java.time.Duration;

/**
 * Circuit breaker settings for a test gateway. A breaker is kept per
 * provider and upstream model. It opens when, over the last
 * {@code slidingWindowSize} calls and once at least
 * {@code minimumNumberOfCalls} were made, the share of failures reaches
 * {@code failureRatePercent}. It stays open for {@code openFor} on the
 * virtual clock, then lets {@code halfOpenProbes} calls through to decide
 * whether to close.
 */
public record CircuitSettings(int slidingWindowSize, int minimumNumberOfCalls, int failureRatePercent, Duration openFor, int halfOpenProbes) {

    public CircuitSettings {
        if (slidingWindowSize < 1 || minimumNumberOfCalls < 1 || halfOpenProbes < 1) {
            throw new IllegalArgumentException("window size, minimum calls and half-open probes must each be at least 1");
        }
        if (failureRatePercent < 1 || failureRatePercent > 100) {
            throw new IllegalArgumentException("failure rate must be 1-100 percent, got " + failureRatePercent);
        }
        Durations.requireNotNegative(openFor, "the open duration");
    }

    /**
     * The default: opens after 2 failures in a row, stays open 5 seconds,
     * closes after 1 good probe. A failure rate over a window, as the
     * starter uses, would also open on one success and one failure, which
     * surprises a test that scripts a single failure.
     */
    public static CircuitSettings forTests() {
        return opensAfter(2);
    }

    /** What the Spring Boot starter uses: window of 5, at least 3 calls, 50 percent, open 5 seconds, 2 probes. */
    public static CircuitSettings starterDefaults() {
        return new CircuitSettings(5, 3, 50, Duration.ofSeconds(5), 2);
    }

    /** Opens after this many failures in a row, stays open 5 seconds, closes after 1 good probe. */
    public static CircuitSettings opensAfter(int consecutiveFailures) {
        return new CircuitSettings(consecutiveFailures, consecutiveFailures, 100, Duration.ofSeconds(5), 1);
    }

    /** The same settings with a different open duration. */
    public CircuitSettings openFor(Duration duration) {
        return new CircuitSettings(slidingWindowSize, minimumNumberOfCalls, failureRatePercent, duration, halfOpenProbes);
    }
}
