package com.aether.gateway.core.domain;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Which provider a stream ended up on and how it got there: what a
 * non-streamed {@link ProviderResponse.Completion} says about its route.
 *
 * @param servedByProvider the provider that served the stream, null when none did
 * @param attemptCount see {@link #attemptCount()}; use {@code upstreamAttempts}
 * @param failoverChain the providers that were tried, in the order they were tried
 * @param upstreamAttempts how many calls were made to providers for this stream, on every provider
 *     tried: retries and failovers included, zero when no provider was called
 * @param servedModel the model that provider was called with: the {@code model} of its chain member
 *     in routing.yaml, which prices are listed by. Null when no provider served the stream
 * @param usage the tokens the provider reported, empty until the chunk that carries them (the last)
 *     has arrived, and for good when it reports none
 * @param cacheHit whether the stream was replayed from a cache, so that no provider was called for
 *     it. The router never sets it
 * @param ignoredParameters the parameters the request asked for that the provider that served the
 *     stream has no equivalent for; the answer was generated without them
 * @param endedBy the provider that served the stream, or the one whose failure it ended with before
 *     its first chunk, and the model it was called with. When every provider failed it is the last
 *     one that was called; empty when none was
 */
public record StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain, int upstreamAttempts,
                                String servedModel, Optional<Usage> usage, boolean cacheHit, Set<RequestParameter> ignoredParameters,
                                Optional<EndedBy> endedBy) {
    public StreamAttribution {
        failoverChain = failoverChain == null ? List.of() : List.copyOf(failoverChain);
        usage = usage == null ? Optional.empty() : usage;
        ignoredParameters = RequestParameter.copyOf(ignoredParameters);
        endedBy = endedBy == null ? Optional.empty() : endedBy;
    }

    /** An attribution of a stream that ended on the provider that served it, if one did. */
    public StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain, int upstreamAttempts,
                             String servedModel, Optional<Usage> usage, boolean cacheHit, Set<RequestParameter> ignoredParameters) {
        this(servedByProvider, attemptCount, failoverChain, upstreamAttempts, servedModel, usage, cacheHit, ignoredParameters,
                Optional.ofNullable(servedByProvider).map(provider -> new EndedBy(provider, servedModel)));
    }

    /** An attribution of a stream that ignored no parameter. */
    public StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain, int upstreamAttempts,
                             String servedModel, Optional<Usage> usage, boolean cacheHit) {
        this(servedByProvider, attemptCount, failoverChain, upstreamAttempts, servedModel, usage, cacheHit, Set.of());
    }

    /** An attribution of a stream that {@code endedBy} served, or that failed on it when {@code servedByProvider} is null. */
    public StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain, int upstreamAttempts,
                             Optional<EndedBy> endedBy) {
        this(servedByProvider, attemptCount, failoverChain, upstreamAttempts,
                servedByProvider == null ? null : endedBy.map(EndedBy::model).orElse(null), Optional.empty(), false, Set.of(), endedBy);
    }

    /** An attribution that does not say which model served the stream or what it used. */
    public StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain, int upstreamAttempts,
                             Set<RequestParameter> ignoredParameters) {
        this(servedByProvider, attemptCount, failoverChain, upstreamAttempts, null, Optional.empty(), false, ignoredParameters);
    }

    /** An attribution that does not say which model served the stream or what it used, and ignored no parameter. */
    public StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain, int upstreamAttempts) {
        this(servedByProvider, attemptCount, failoverChain, upstreamAttempts, Set.of());
    }

    /** The attribution of a stream replayed from a cache; {@code original} is what the call it was kept from used. */
    public static StreamAttribution fromCache(Usage original) {
        return new StreamAttribution(null, 0, List.of(), 0, null, Optional.ofNullable(original), true);
    }

    /** This attribution with the usage the provider has now reported. */
    public StreamAttribution withUsage(Usage reported) {
        return new StreamAttribution(servedByProvider, attemptCount, failoverChain, upstreamAttempts, servedModel,
                Optional.ofNullable(reported), cacheHit, ignoredParameters, endedBy);
    }

    /**
     * The error that a stream ending on this route with {@code failure}
     * amounts to, saying about the route what the error of a call that is
     * not streamed says.
     */
    public ProviderResponse.ProviderError errorOf(ProviderStreamException failure) {
        return new ProviderResponse.ProviderError(failure.errorCode(), failure.getMessage(), failure.httpStatus(), failure.retryable(),
                attemptCount, failoverChain, upstreamAttempts, failure.retryAfter(), failure.usage().or(() -> usage),
                failure.providerCode(), endedBy);
    }

    /** An attribution whose total number of provider calls is not stated: taken to be {@code attemptCount}. */
    public StreamAttribution(String servedByProvider, int attemptCount, List<String> failoverChain) {
        this(servedByProvider, attemptCount, failoverChain, attemptCount);
    }

    /**
     * Tries made on the provider that served the stream, retries included,
     * or how many providers were tried when none did. Up to 1.6.0 the gateway
     * sent this number as {@code X-Aether-Attempts}.
     *
     * @deprecated use {@link #upstreamAttempts()}, every provider call made
     *     for the stream. To be removed in 2.0.
     */
    @Deprecated(since = "1.7")
    @Override
    public int attemptCount() {
        return attemptCount;
    }
}
