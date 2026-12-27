package com.aether.gateway.core.domain;

import java.util.List;

/**
 * Which provider a stream ended up on and how it got there: what a
 * non-streamed {@link ProviderResponse.Completion} says about its route.
 *
 * @param servedByProvider the provider that served the stream, null when none did
 * @param attemptCount see {@link #attemptCount()}; use {@code upstreamAttempts}
 * @param failoverChain the providers the router turned to, in order
 * @param upstreamAttempts how many calls were made to providers for this stream, on every provider
 *     tried: retries and failovers included, zero when no provider was called
 */
public record StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain, int upstreamAttempts) {
    public StreamAttribution {
        failoverChain = failoverChain == null ? List.of() : List.copyOf(failoverChain);
    }

    /** An attribution whose total number of provider calls is not stated: taken to be {@code attemptCount}. */
    public StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain) {
        this(servedByProvider, attemptCount, failoverChain, attemptCount);
    }

    /**
     * Tries made on the provider that served the stream, retries
     * included, or how many providers were tried when none did. This is
     * the number the gateway sends as {@code X-Aether-Attempts} and stores
     * as {@code attempt_count} for a streamed chat completion.
     *
     * @deprecated the name promises more than the number holds. Use
     *     {@link #upstreamAttempts()} for every provider call made for the
     *     stream.
     */
    @Deprecated
    @Override
    public int attemptCount() {
        return attemptCount;
    }
}
