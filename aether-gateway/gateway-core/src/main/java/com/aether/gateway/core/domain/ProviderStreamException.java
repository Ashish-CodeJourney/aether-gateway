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

    public ProviderStreamException(int httpStatus, String errorCode, String message, boolean retryable) {
        this(httpStatus, errorCode, message, retryable, Optional.empty());
    }

    /** {@code retryAfter} is how long the provider asked to be left alone, empty when it did not say. */
    public ProviderStreamException(int httpStatus, String errorCode, String message, boolean retryable, Optional<Duration> retryAfter) {
        super(message);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
        this.retryable = retryable;
        this.retryAfter = RetryAfter.usable(retryAfter);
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
}
