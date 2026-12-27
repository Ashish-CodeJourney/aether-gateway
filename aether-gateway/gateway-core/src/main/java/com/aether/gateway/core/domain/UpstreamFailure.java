package com.aether.gateway.core.domain;

/**
 * One failed call to an upstream provider, classified (issue #187).
 * Adapters build every failure through this type, so the same failure
 * has the same status, code and retryability whichever provider it came
 * from and whether the call was a chat completion, a stream or an
 * embeddings request.
 *
 * <p>{@code retryable} follows {@link FailureClassifier#isRetryable(int)}
 * for a status the provider sent, and is always true for a failure to
 * get a usable answer at all: an unreachable host, a timeout, a
 * connection lost part-way, an empty or unreadable body.
 */
public record UpstreamFailure(int httpStatus, String errorCode, String message, boolean retryable) {

    /** The provider answered with an error status. */
    public static final String PROVIDER_ERROR = "provider_error";
    /** No connection to the provider: DNS, connect, TLS, or the connection was closed before any response. */
    public static final String UNREACHABLE = "provider_unreachable";
    /** The provider did not answer in time. */
    public static final String TIMEOUT = "provider_timeout";
    /** The provider answered 200 with a body that is empty or cannot be read as its documented format. */
    public static final String INVALID_RESPONSE = "provider_invalid_response";
    /** The connection was lost while the response was being read, for example in the middle of a stream. */
    public static final String CONNECTION_LOST = "provider_connection_lost";

    /**
     * Issue #198: the provider was not called because the gateway has no
     * credentials for it. The router passes over such a provider without
     * retrying it or counting the attempt against its circuit breaker.
     */
    public static final String CREDENTIALS_MISSING = "provider_credentials_missing";

    private static final int UNAUTHORIZED = 401;
    private static final int BAD_GATEWAY = 502;
    private static final int GATEWAY_TIMEOUT = 504;

    public static UpstreamFailure httpStatus(int status, String message) {
        return of(status, PROVIDER_ERROR, message);
    }

    /** A failure with a provider-specific code, retryable by its status. */
    public static UpstreamFailure of(int status, String errorCode, String message) {
        return new UpstreamFailure(status, errorCode, message, FailureClassifier.isRetryable(status));
    }

    public static UpstreamFailure unreachable(String message) {
        return new UpstreamFailure(BAD_GATEWAY, UNREACHABLE, message, true);
    }

    public static UpstreamFailure timedOut(String message) {
        return new UpstreamFailure(GATEWAY_TIMEOUT, TIMEOUT, message, true);
    }

    public static UpstreamFailure invalidResponse(String message) {
        return new UpstreamFailure(BAD_GATEWAY, INVALID_RESPONSE, message, true);
    }

    public static UpstreamFailure connectionLost(String message) {
        return new UpstreamFailure(BAD_GATEWAY, CONNECTION_LOST, message, true);
    }

    public static UpstreamFailure credentialsMissing(String message) {
        return new UpstreamFailure(UNAUTHORIZED, CREDENTIALS_MISSING, message, false);
    }

    /** A stream failure an adapter has already classified, unchanged. */
    public static UpstreamFailure from(ProviderStreamException failure) {
        return new UpstreamFailure(failure.httpStatus(), failure.errorCode(), failure.getMessage(), failure.retryable());
    }

    public ProviderResponse.ProviderError asProviderError() {
        return new ProviderResponse.ProviderError(errorCode, message, httpStatus, retryable);
    }

    public ProviderStreamException asStreamException() {
        return new ProviderStreamException(httpStatus, errorCode, message, retryable);
    }

    public EmbeddingOutcome.Failure asEmbeddingFailure() {
        return new EmbeddingOutcome.Failure(asProviderError());
    }
}
