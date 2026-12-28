package com.aether.gateway.core.domain;

import java.time.Duration;
import java.util.Optional;

/**
 * A streaming provider call that failed at the provider: rejected
 * (4xx), errored (5xx) or unreachable. Streaming adapters signal it as
 * the stream's error so the proxy can answer with the provider's real
 * status, the same as a non-streaming {@link ProviderResponse.ProviderError}.
 */
public final class ProviderStreamException extends RuntimeException {

    private final int httpStatus;
    private final String errorCode;
    private final boolean retryable;
    private final transient Optional<Duration> retryAfter;
    private final transient Optional<Usage> usage;
    private final transient Optional<String> providerCode;

    public ProviderStreamException(int httpStatus, String errorCode, String message, boolean retryable) {
        this(httpStatus, errorCode, message, retryable, Optional.empty());
    }

    /** {@code retryAfter} is how long the provider asked to be left alone, empty when it did not say. */
    public ProviderStreamException(int httpStatus, String errorCode, String message, boolean retryable, Optional<Duration> retryAfter) {
        this(httpStatus, errorCode, message, retryable, retryAfter, Optional.empty(), Optional.empty());
    }

    /** {@code usage} and {@code providerCode} as in {@link ProviderResponse.ProviderError}. */
    public ProviderStreamException(int httpStatus, String errorCode, String message, boolean retryable, Optional<Duration> retryAfter,
                                   Optional<Usage> usage, Optional<String> providerCode) {
        super(message);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
        this.retryable = retryable;
        this.retryAfter = RetryAfter.usable(errorCode, retryAfter);
        this.usage = usage == null ? Optional.empty() : usage;
        this.providerCode = ProviderErrorCode.usable(errorCode, providerCode);
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String errorCode() {
        return errorCode;
    }

    public boolean retryable() {
        return retryable;
    }

    /**
     * How long to wait before the next request. From an adapter it is
     * what the provider asked for; from the router, once every provider
     * has failed, the shortest such wait among them.
     */
    public Optional<Duration> retryAfter() {
        return retryAfter == null ? Optional.empty() : retryAfter;
    }

    /** What the provider reported it had used although it gave no answer, as it may for blocked content. */
    public Optional<Usage> usage() {
        return usage == null ? Optional.empty() : usage;
    }

    /** The provider's own name for the error when it refused the credentials, for the operator's log only. */
    public Optional<String> providerCode() {
        return providerCode == null ? Optional.empty() : providerCode;
    }
}
