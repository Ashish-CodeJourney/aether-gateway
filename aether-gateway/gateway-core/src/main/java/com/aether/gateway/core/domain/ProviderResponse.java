package com.aether.gateway.core.domain;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * What a provider call, or a routed call, came back with. A sealed
 * interface, so a {@code switch} over a response has to handle all three
 * outcomes: a {@link Completion}, a {@link StreamChunk} or a
 * {@link ProviderError}. Failure is data, never an exception.
 */
public sealed interface ProviderResponse permits
        ProviderResponse.Completion,
        ProviderResponse.StreamChunk,
        ProviderResponse.ProviderError {

    /**
     * A successful, non-streamed answer.
     *
     * <p>{@code servedByProvider}, {@code failoverChain} and the two
     * attempt counts describe the route the call took. They are filled in
     * by the router once it has walked the chain; a response straight from
     * a provider adapter, which knows nothing of retries or failover, has
     * no provider name, an empty chain and one attempt.
     *
     * @param servedByProvider the provider that answered
     * @param attemptCount see {@link #attemptCount()}; use {@code upstreamAttempts}
     * @param failoverChain the providers that were tried, in the order they were tried, ending with the one that answered. A
     *     provider the request came back to is there twice; one that was passed over is not there
     * @param upstreamAttempts how many calls were made to providers for this request, on every
     *     provider tried: retries and failovers included. A provider that was skipped because its
     *     circuit was open or its bulkhead full was not called and is not counted.
     * @param servedModel the model the provider that answered was called with: the {@code model} of
     *     its chain member in routing.yaml, which prices are listed by. {@code response().model()} is
     *     the name the provider reports, often a dated snapshot. Null when no router was involved
     * @param cacheHit whether the answer came from a cache, so that no provider was called for it.
     *     The router never sets it; code that keeps answers does, with {@link #fromCache}
     * @param ignoredParameters the parameters the request asked for that the provider that answered
     *     has no equivalent for; the answer was generated without them
     */
    record Completion(ChatCompletionResponse response, String servedByProvider, int attemptCount, List<String> failoverChain,
                      int upstreamAttempts, String servedModel, boolean cacheHit, Set<RequestParameter> ignoredParameters)
            implements ProviderResponse {
        public Completion {
            failoverChain = failoverChain == null ? List.of() : List.copyOf(failoverChain);
            ignoredParameters = RequestParameter.copyOf(ignoredParameters);
        }

        /** A completion that ignored no parameter. */
        public Completion(ChatCompletionResponse response, String servedByProvider, int attemptCount, List<String> failoverChain,
                          int upstreamAttempts, String servedModel, boolean cacheHit) {
            this(response, servedByProvider, attemptCount, failoverChain, upstreamAttempts, servedModel, cacheHit, Set.of());
        }

        /** A completion that does not say which model it was served by, and was not cached. */
        public Completion(ChatCompletionResponse response, String servedByProvider, int attemptCount, List<String> failoverChain,
                          int upstreamAttempts, Set<RequestParameter> ignoredParameters) {
            this(response, servedByProvider, attemptCount, failoverChain, upstreamAttempts, null, false, ignoredParameters);
        }

        /** A completion that does not say which model it was served by, and was not cached. */
        public Completion(ChatCompletionResponse response, String servedByProvider, int attemptCount, List<String> failoverChain,
                          int upstreamAttempts) {
            this(response, servedByProvider, attemptCount, failoverChain, upstreamAttempts, null, false);
        }

        /** A completion that was not cached. */
        public Completion(ChatCompletionResponse response, String servedByProvider, int attemptCount, List<String> failoverChain,
                          int upstreamAttempts, String servedModel) {
            this(response, servedByProvider, attemptCount, failoverChain, upstreamAttempts, servedModel, false);
        }

        /** The provider that answered and the model it was called with; empty when no provider was called or no router was involved. */
        public Optional<EndedBy> endedBy() {
            return Optional.ofNullable(servedByProvider).map(provider -> new EndedBy(provider, servedModel));
        }

        /** This completion with another answer in place of its own, routed as this one was. */
        public Completion withResponse(ChatCompletionResponse replacement) {
            return new Completion(replacement, servedByProvider, attemptCount, failoverChain, upstreamAttempts, servedModel, cacheHit,
                    ignoredParameters);
        }

        /** An answer taken from a cache: no provider, no attempts. Its usage is what the original call used. */
        public static Completion fromCache(ChatCompletionResponse response) {
            return new Completion(response, null, 0, List.of(), 0, null, true);
        }

        /** A completion whose total number of provider calls is not stated: taken to be {@code attemptCount}. */
        public Completion(ChatCompletionResponse response, String servedByProvider, int attemptCount, List<String> failoverChain) {
            this(response, servedByProvider, attemptCount, failoverChain, attemptCount);
        }

        public Completion(ChatCompletionResponse response) {
            this(response, null, 1, List.of(), 1);
        }

        /**
         * What the model said: its text, and the tools it asks to have
         * run. {@link ChatCompletionRequestBuilder#toolResults} sends the
         * results back.
         */
        public ChatMessage message() {
            return response.choices().getFirst().message();
        }

        /**
         * Tries made on the provider that answered, retries included; tries on
         * providers the router gave up on before it are not counted. A call that
         * tried the primary twice and was answered by the fallback at once
         * reports 1. Up to 1.6.0 the gateway sent this number as
         * {@code X-Aether-Attempts}.
         *
         * @deprecated use {@link #upstreamAttempts()}, every provider call made
         *     for the request. To be removed in 2.0.
         */
        @Deprecated(since = "1.7")
        @Override
        public int attemptCount() {
            return attemptCount;
        }
    }

    /**
     * {@code finishReason} is the provider's own reason when it gave one
     * (e.g. "tool_calls"); null leaves the choice to the caller, which
     * reports "stop" for a last chunk.
     *
     * <p>{@code usage} is the provider's own token count for the whole
     * stream, set on the last chunk by adapters whose provider reports
     * one. Null means none was reported, and the caller falls back to
     * its pre-request estimate.
     */
    record StreamChunk(String id, int index, String deltaContent, boolean last, List<ToolCallDelta> toolCallDeltas, String finishReason,
                       Usage usage, ThinkingBlock thinkingDelta)
            implements ProviderResponse {
        public StreamChunk {
            toolCallDeltas = toolCallDeltas == null ? List.of() : List.copyOf(toolCallDeltas);
        }

        public StreamChunk(String id, int index, String deltaContent, boolean last, List<ToolCallDelta> toolCallDeltas, String finishReason,
                           Usage usage) {
            this(id, index, deltaContent, last, toolCallDeltas, finishReason, usage, null);
        }

        public static StreamChunk thinking(String id, int index, ThinkingBlock thinkingDelta) {
            return new StreamChunk(id, index, "", false, List.of(), null, null, thinkingDelta);
        }

        public StreamChunk(String id, int index, String deltaContent, boolean last, List<ToolCallDelta> toolCallDeltas, String finishReason) {
            this(id, index, deltaContent, last, toolCallDeltas, finishReason, null);
        }

        public StreamChunk(String id, int index, String deltaContent, boolean last) {
            this(id, index, deltaContent, last, List.of(), null);
        }
    }

    /**
     * A failed call: the provider's own error, or the router's when no
     * provider could serve the request ({@code no_healthy_provider},
     * {@code unknown_route}).
     *
     * @param attemptCount see {@link #attemptCount()}; use {@code upstreamAttempts}
     * @param failoverChain the providers that were tried, in the order they were tried
     * @param upstreamAttempts how many calls were made to providers for this request, on every
     *     provider tried: retries and failovers included, zero when no provider was called
     * @param retryAfter how long to wait before the next request, empty when nobody said. From an
     *     adapter it is what the provider asked for. From the router, once every provider has
     *     failed, it is the shortest such wait among them, and the gateway sends it as
     *     {@code Retry-After}. A refused key never has one
     * @param usage what the provider reported it had used although it gave no answer, as it may for
     *     blocked content; empty when it reported none
     * @param providerCode the provider's own name for the error when it refused the credentials, such
     *     as {@code invalid_api_key}. For the operator's log only: it is not sent to a client
     * @param endedBy the provider this failure is from. For {@code no_healthy_provider} it is the last
     *     one that was called; empty when none was, and in an error straight from an adapter
     */
    record ProviderError(String errorCode, String message, int httpStatus, boolean retryable, int attemptCount, List<String> failoverChain,
                         int upstreamAttempts, Optional<Duration> retryAfter, Optional<Usage> usage, Optional<String> providerCode,
                         Optional<EndedBy> endedBy)
            implements ProviderResponse {
        public ProviderError {
            failoverChain = failoverChain == null ? List.of() : List.copyOf(failoverChain);
            retryAfter = RetryAfter.usable(errorCode, retryAfter);
            usage = usage == null ? Optional.empty() : usage;
            providerCode = ProviderErrorCode.usable(errorCode, providerCode);
            endedBy = endedBy == null ? Optional.empty() : endedBy;
        }

        /** An error of a provider that reported no usage and gave no name of its own for it. */
        public ProviderError(String errorCode, String message, int httpStatus, boolean retryable, int attemptCount, List<String> failoverChain,
                             int upstreamAttempts, Optional<Duration> retryAfter) {
            this(errorCode, message, httpStatus, retryable, attemptCount, failoverChain, upstreamAttempts, retryAfter, Optional.empty());
        }

        /** An error that ended on a provider which reported no usage and gave no name of its own for it. */
        public ProviderError(String errorCode, String message, int httpStatus, boolean retryable, int attemptCount, List<String> failoverChain,
                             int upstreamAttempts, Optional<Duration> retryAfter, Optional<EndedBy> endedBy) {
            this(errorCode, message, httpStatus, retryable, attemptCount, failoverChain, upstreamAttempts, retryAfter, Optional.empty(), Optional.empty(),
                    endedBy);
        }

        /** An error with no word on when to come back. */
        public ProviderError(String errorCode, String message, int httpStatus, boolean retryable, int attemptCount, List<String> failoverChain,
                             int upstreamAttempts) {
            this(errorCode, message, httpStatus, retryable, attemptCount, failoverChain, upstreamAttempts, Optional.empty());
        }

        /** This error with the wait to observe before the next request. */
        public ProviderError withRetryAfter(Optional<Duration> hint) {
            return new ProviderError(errorCode, message, httpStatus, retryable, attemptCount, failoverChain, upstreamAttempts, hint,
                    usage, providerCode, endedBy);
        }

        /** This error with what the provider reported it had used. */
        public ProviderError withUsage(Optional<Usage> reported) {
            return new ProviderError(errorCode, message, httpStatus, retryable, attemptCount, failoverChain, upstreamAttempts, retryAfter,
                    reported, providerCode, endedBy);
        }

        /** This error with the provider's own name for it. */
        public ProviderError withProviderCode(Optional<String> name) {
            return new ProviderError(errorCode, message, httpStatus, retryable, attemptCount, failoverChain, upstreamAttempts, retryAfter,
                    usage, name, endedBy);
        }

        /** This error with the provider it ended on. */
        public ProviderError withEndedBy(Optional<EndedBy> provider) {
            return new ProviderError(errorCode, message, httpStatus, retryable, attemptCount, failoverChain, upstreamAttempts, retryAfter,
                    usage, providerCode, provider);
        }

        /** An error whose total number of provider calls is not stated: taken to be {@code attemptCount}. */
        public ProviderError(String errorCode, String message, int httpStatus, boolean retryable, int attemptCount, List<String> failoverChain) {
            this(errorCode, message, httpStatus, retryable, attemptCount, failoverChain, attemptCount);
        }

        public ProviderError(String errorCode, String message, int httpStatus, boolean retryable) {
            this(errorCode, message, httpStatus, retryable, 1, List.of(), 1);
        }

        /**
         * Not one number: for an error a provider returned, the tries made on
         * that provider; for {@code no_healthy_provider}, how many providers
         * were tried. Up to 1.6.0 the gateway sent this number as
         * {@code X-Aether-Attempts}.
         *
         * @deprecated use {@link #upstreamAttempts()} for every provider call
         *     made for the request, and {@link #failoverChain()} for the providers
         *     tried. To be removed in 2.0.
         */
        @Deprecated(since = "1.7")
        @Override
        public int attemptCount() {
            return attemptCount;
        }
    }
}
