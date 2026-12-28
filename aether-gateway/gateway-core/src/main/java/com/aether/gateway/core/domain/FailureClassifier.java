package com.aether.gateway.core.domain;

/**
 * The one rule for which upstream failures are worth retrying and
 * failing over, shared by chat, streaming and embeddings and by every
 * provider adapter.
 *
 * <p>A request timeout (408), a rate limit (429) and any server error
 * (5xx, including 529 "overloaded" and the 52x statuses a CDN in front
 * of a provider answers with) are the provider's trouble, not the
 * request's, so another provider may well answer. Any other 4xx is the
 * request's own fault and would fail everywhere, except a 401 or 403:
 * those are about the gateway's credentials for that one provider, and
 * {@link UpstreamFailure#credentialsRefused} flags them retryable.
 */
public final class FailureClassifier {

    private static final int FORBIDDEN = 403;
    private static final int REQUEST_TIMEOUT = 408;
    private static final int TOO_MANY_REQUESTS = 429;
    private static final String TIMED_OUT = "provider_timeout";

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

    /**
     * Whether the router asks the same provider again before it moves on.
     * It does for every failure that fails over, with two exceptions. A
     * provider that did not answer in time has already cost the request a
     * whole limit, and asking it again would cost another. One that
     * refused the gateway's credentials would refuse them again.
     */
    public static boolean retriesOnTheSameProvider(ProviderResponse.ProviderError error) {
        return failsOver(error) && worthAskingAgain(error.errorCode());
    }

    /** The streaming counterpart of {@link #retriesOnTheSameProvider(ProviderResponse.ProviderError)}: the same rule. */
    public static boolean retriesOnTheSameProvider(ProviderStreamException failure) {
        return failsOver(failure) && worthAskingAgain(failure.errorCode());
    }

    private static boolean worthAskingAgain(String errorCode) {
        return !TIMED_OUT.equals(errorCode) && !UpstreamFailure.AUTH_FAILED.equals(errorCode);
    }

    /** The streaming counterpart of {@link #failsOver(ProviderResponse.ProviderError)}: the same rule. */
    public static boolean failsOver(ProviderStreamException failure) {
        return failure.retryable() || isRetryable(failure.httpStatus());
    }

    /**
     * The gateway has no credentials for this provider, so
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

    /**
     * Whether this failure is left out of the provider's circuit breaker
     * although it fails over. A 403 may be about one caller's request (a
     * firewall rule, a region, a model that is not enabled), so counting
     * it would let one caller take the provider away from all of them. A
     * 401 is about the key every caller shares, and counts.
     */
    public static boolean saysNothingAboutTheProvidersHealth(ProviderResponse.ProviderError error) {
        return isMissingCredentials(error) || isForbidden(error.errorCode(), error.httpStatus());
    }

    /** The streaming counterpart of {@link #saysNothingAboutTheProvidersHealth(ProviderResponse.ProviderError)}. */
    public static boolean saysNothingAboutTheProvidersHealth(ProviderStreamException failure) {
        return isMissingCredentials(failure) || isForbidden(failure.errorCode(), failure.httpStatus());
    }

    private static boolean isForbidden(String errorCode, int httpStatus) {
        return httpStatus == FORBIDDEN && UpstreamFailure.AUTH_FAILED.equals(errorCode);
    }
}
