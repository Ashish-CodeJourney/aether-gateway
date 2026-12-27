package com.aether.gateway.core.domain;

/**
 * F3.5: the one rule for which upstream failures are worth retrying and
 * failing over, shared by chat, streaming and embeddings and by every
 * provider adapter (issue #187).
 *
 * <p>A request timeout (408), a rate limit (429) and any server error
 * (5xx, including 529 "overloaded" and the 52x statuses a CDN in front
 * of a provider answers with) are the provider's trouble, not the
 * request's, so another provider may well answer. Any other 4xx is the
 * request's own fault and would fail everywhere.
 */
public final class FailureClassifier {

    private static final int REQUEST_TIMEOUT = 408;
    private static final int TOO_MANY_REQUESTS = 429;

    private FailureClassifier() {
    }

    public static boolean isRetryable(int httpStatus) {
        return httpStatus == REQUEST_TIMEOUT || httpStatus == TOO_MANY_REQUESTS || (httpStatus >= 500 && httpStatus <= 599);
    }

    /**
     * Whether the router retries this error and then moves on to the next
     * chain member. The status rule holds whatever the adapter flagged;
     * the flag lets an adapter mark a failure it knows is transient when
     * the status alone does not say so (a connection failure, a provider's
     * typed "throttled" signal).
     */
    public static boolean failsOver(ProviderResponse.ProviderError error) {
        return error.retryable() || isRetryable(error.httpStatus());
    }

    /** The streaming counterpart of {@link #failsOver(ProviderResponse.ProviderError)}: the same rule. */
    public static boolean failsOver(ProviderStreamException failure) {
        return failure.retryable() || isRetryable(failure.httpStatus());
    }

    /**
     * Issue #198: the gateway has no credentials for this provider, so
     * nothing was sent upstream. Unlike a 401 the provider itself
     * answered, this says nothing about the request: the router moves
     * on to the next chain member, without retrying and without
     * counting the attempt for or against the provider's breaker.
     */
    public static boolean isMissingCredentials(ProviderResponse.ProviderError error) {
        return UpstreamFailure.CREDENTIALS_MISSING.equals(error.errorCode());
    }

    /** The streaming counterpart of {@link #isMissingCredentials(ProviderResponse.ProviderError)}. */
    public static boolean isMissingCredentials(ProviderStreamException failure) {
        return UpstreamFailure.CREDENTIALS_MISSING.equals(failure.errorCode());
    }
}
