package com.aether.gateway.core.domain;

import java.time.Duration;
import java.util.Optional;

/**
 * One failed call to an upstream provider, classified.
 * Adapters build every failure through this type, so the same failure
 * has the same status, code and retryability whichever provider it came
 * from and whether the call was a chat completion, a stream or an
 * embeddings request.
 *
 * <p>{@code retryable} follows {@link FailureClassifier#isRetryable(int)}
 * for a status the provider sent, and is always true for a failure to
 * get a usable answer at all: an unreachable host, a timeout, a
 * connection lost part-way, an empty or unreadable body.
 *
 * @param retryAfter how long the provider asked to be left alone, empty when it did not say and always for a refused key
 * @param usage what the provider reported it had used although it gave no answer, empty when it reported none
 * @param providerCode the provider's own name for a refusal of the credentials, for the operator's log only
 */
public record UpstreamFailure(int httpStatus, String errorCode, String message, boolean retryable, Optional<Duration> retryAfter,
                              Optional<Usage> usage, Optional<String> providerCode) {

    public UpstreamFailure {
        retryAfter = RetryAfter.usable(errorCode, retryAfter);
        usage = usage == null ? Optional.empty() : usage;
        providerCode = ProviderErrorCode.usable(errorCode, providerCode);
    }

    /** A failure whose provider reported no usage and gave no name of its own for it. */
    public UpstreamFailure(int httpStatus, String errorCode, String message, boolean retryable, Optional<Duration> retryAfter) {
        this(httpStatus, errorCode, message, retryable, retryAfter, Optional.empty(), Optional.empty());
    }

    /** A failure whose provider did not say when to come back. */
    public UpstreamFailure(int httpStatus, String errorCode, String message, boolean retryable) {
        this(httpStatus, errorCode, message, retryable, Optional.empty());
    }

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
     * The provider was not called because the gateway has no
     * credentials for it. The router passes over such a provider without
     * retrying it or counting the attempt against its circuit breaker.
     */
    public static final String CREDENTIALS_MISSING = "provider_credentials_missing";

    /**
     * The provider refused the credentials it was called with. That says
     * nothing about the request, so the router tries the next provider,
     * unless the key was the caller's own ({@link #ofTheCallersKey}).
     */
    public static final String AUTH_FAILED = "provider_auth_failed";

    /**
     * The provider's content filter blocked the request or the answer.
     * It ends the request: another provider is not asked to say what this
     * one would not, and nothing is held against the provider.
     */
    public static final String CONTENT_FILTERED = "content_filtered";

    private static final int BAD_REQUEST = 400;
    private static final int UNAUTHORIZED = 401;
    private static final int FORBIDDEN = 403;
    private static final int BAD_GATEWAY = 502;
    private static final int GATEWAY_TIMEOUT = 504;

    /** The provider answered with an error status. A 401 or 403 is about the credentials: see {@link #credentialsRefused}. */
    public static UpstreamFailure httpStatus(int status, String message) {
        return status == UNAUTHORIZED || status == FORBIDDEN
                ? credentialsRefused(status)
                : of(status, PROVIDER_ERROR, message);
    }

    /** Without the provider's own words, which may quote part of the key. */
    public static UpstreamFailure credentialsRefused(int status) {
        return new UpstreamFailure(status, AUTH_FAILED, "The provider refused the credentials it was called with (status " + status + ")", true);
    }

    /** {@code reason} is what the provider says it found, such as {@code violence}, when it says so. */
    public static UpstreamFailure contentFiltered(Optional<String> reason) {
        return new UpstreamFailure(BAD_REQUEST, CONTENT_FILTERED,
                "The provider's content filter blocked this request or its answer" + reason.map(found -> ": " + found).orElse(""), false);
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
        return new UpstreamFailure(failure.httpStatus(), failure.errorCode(), failure.getMessage(), failure.retryable(),
                failure.retryAfter(), failure.usage(), failure.providerCode());
    }

    /** A failure an adapter has already reported, unchanged. */
    public static UpstreamFailure from(ProviderResponse.ProviderError error) {
        return new UpstreamFailure(error.httpStatus(), error.errorCode(), error.message(), error.retryable(), error.retryAfter(),
                error.usage(), error.providerCode());
    }

    /**
     * This failure when the credentials belonged to the caller. A refused
     * key of its own is the caller's to fix, so the request ends there
     * and is not billed to another provider's key.
     */
    public UpstreamFailure ofTheCallersKey() {
        return AUTH_FAILED.equals(errorCode) ? new UpstreamFailure(httpStatus, errorCode, message, false, retryAfter, usage, providerCode) : this;
    }

    /** This failure with the wait its provider asked for. */
    public UpstreamFailure withRetryAfter(Optional<Duration> hint) {
        return new UpstreamFailure(httpStatus, errorCode, message, retryable, hint, usage, providerCode);
    }

    /** This failure with what its provider reported it had used. */
    public UpstreamFailure withUsage(Optional<Usage> reported) {
        return new UpstreamFailure(httpStatus, errorCode, message, retryable, retryAfter, reported, providerCode);
    }

    /** This failure with its provider's own name for it, kept only when it can be nothing but a name. */
    public UpstreamFailure withProviderCode(Optional<String> name) {
        return new UpstreamFailure(httpStatus, errorCode, message, retryable, retryAfter, usage, name);
    }

    public ProviderResponse.ProviderError asProviderError() {
        return new ProviderResponse.ProviderError(errorCode, message, httpStatus, retryable).withRetryAfter(retryAfter).withUsage(usage).withProviderCode(providerCode);
    }

    public ProviderStreamException asStreamException() {
        return new ProviderStreamException(httpStatus, errorCode, message, retryable, retryAfter, usage, providerCode);
    }

    public EmbeddingOutcome.Failure asEmbeddingFailure() {
        return new EmbeddingOutcome.Failure(asProviderError());
    }
}
