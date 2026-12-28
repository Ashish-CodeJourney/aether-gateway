package com.aether.gateway.core.domain;

import java.util.List;
import java.util.Optional;

/**
 * Which provider a stream ended up on and how it got there: what a
 * non-streamed {@link ProviderResponse.Completion} says about its route.
 *
 * @param servedByProvider the provider that served the stream, null when none did
 * @param attemptCount see {@link #attemptCount()}; use {@code upstreamAttempts}
 * @param failoverChain the providers that were tried, in the order they were tried
 * @param upstreamAttempts how many calls were made to providers for this stream, on every provider
 *     tried: retries and failovers included, zero when no provider was called
 * @param endedBy the provider that served the stream, or the one whose failure it ended with before
 *     its first chunk, and the model it was called with. When every provider failed it is the last
 *     one that was called; empty when none was
 */
public record StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain, int upstreamAttempts,
                                Optional<EndedBy> endedBy) {
    public StreamAttribution {
        failoverChain = failoverChain == null ? List.of() : List.copyOf(failoverChain);
        endedBy = endedBy == null ? Optional.empty() : endedBy;
    }

    /** An attribution that names no model: it ended on the provider that served it, if one did. */
    public StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain, int upstreamAttempts) {
        this(servedByProvider, attemptCount, failoverChain, upstreamAttempts,
                Optional.ofNullable(servedByProvider).map(provider -> new EndedBy(provider, null)));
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
