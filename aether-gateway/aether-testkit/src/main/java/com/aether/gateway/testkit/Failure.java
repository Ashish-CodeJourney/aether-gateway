package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * A provider failure to simulate. Each one is turned into exactly what a
 * real adapter hands the router for the same fault, so retries, failover
 * and circuit breakers react as they do in production:
 *
 * <ul>
 *   <li>an HTTP status becomes a {@code provider_error} carrying that
 *       status. A chat call treats 429, 503 and 504 as retryable; a
 *       streaming call treats 429 and every 5xx as retryable.</li>
 *   <li>a timeout or a connection reset becomes a retryable
 *       {@code provider_unreachable} (502).</li>
 *   <li>a malformed response becomes a retryable
 *       {@code provider_unreachable} (502) for a chat call, and a
 *       {@link MalformedStreamException} for a stream.</li>
 * </ul>
 *
 * Instances are immutable; every modifier returns a new one.
 */
public final class Failure {

    private enum Kind {
        STATUS, TIMEOUT, CONNECTION_RESET, MALFORMED
    }

    private static final Map<Integer, String> REASONS = Map.ofEntries(
            Map.entry(400, "Bad Request"),
            Map.entry(401, "Unauthorized"),
            Map.entry(403, "Forbidden"),
            Map.entry(404, "Not Found"),
            Map.entry(408, "Request Timeout"),
            Map.entry(409, "Conflict"),
            Map.entry(413, "Content Too Large"),
            Map.entry(422, "Unprocessable Content"),
            Map.entry(429, "Too Many Requests"),
            Map.entry(500, "Internal Server Error"),
            Map.entry(502, "Bad Gateway"),
            Map.entry(503, "Service Unavailable"),
            Map.entry(504, "Gateway Timeout"),
            Map.entry(529, "Overloaded"));

    private final Kind kind;
    private final int status;
    private final Duration latency;
    private final Optional<Boolean> retryable;
    private final Optional<String> message;
    private final Optional<Duration> retryAfter;

    private Failure(Kind kind, int status, Duration latency, Optional<Boolean> retryable, Optional<String> message,
                    Optional<Duration> retryAfter) {
        this.kind = kind;
        this.status = status;
        this.latency = latency;
        this.retryable = retryable;
        this.message = message;
        this.retryAfter = retryAfter;
    }

    private static Failure of(Kind kind, int status, Duration latency) {
        return new Failure(kind, status, latency, Optional.empty(), Optional.empty(), Optional.empty());
    }

    /** HTTP 429. */
    public static Failure rateLimited() {
        return status(429);
    }

    /** HTTP 500. Terminal for a chat call (no failover), retryable for a stream, as the real adapters classify it. */
    public static Failure serverError() {
        return status(500);
    }

    /** HTTP 503. */
    public static Failure serviceUnavailable() {
        return status(503);
    }

    /** Any HTTP error status, 400 to 599. */
    public static Failure status(int httpStatus) {
        if (httpStatus < 400 || httpStatus > 599) {
            throw new IllegalArgumentException("a failure status must be 400-599, got " + httpStatus);
        }
        return of(Kind.STATUS, httpStatus, Duration.ZERO);
    }

    /** The provider does not answer; the call gives up after {@code after}, which passes on the virtual clock. */
    public static Failure timeout(Duration after) {
        return of(Kind.TIMEOUT, 502, Durations.requireNotNegative(after, "a timeout"));
    }

    /** The connection is refused or reset before any response arrives. */
    public static Failure connectionReset() {
        return of(Kind.CONNECTION_RESET, 502, Duration.ZERO);
    }

    /** The provider answers 200 with a body that cannot be parsed. */
    public static Failure malformedResponse() {
        return of(Kind.MALFORMED, 502, Duration.ZERO);
    }

    /** Time that passes on the virtual clock before the failure happens. */
    public Failure after(Duration delay) {
        return new Failure(kind, status, Durations.requireNotNegative(delay, "a delay"), retryable, message, retryAfter);
    }

    /**
     * Overrides whether the failure counts as retryable, the way an
     * adapter does for a status only its own provider uses (Anthropic's
     * 529, for example).
     */
    public Failure retryable(boolean isRetryable) {
        return new Failure(kind, status, latency, Optional.of(isRetryable), message, retryAfter);
    }

    /** Replaces the default error text. */
    public Failure message(String text) {
        return new Failure(kind, status, latency, retryable, Optional.of(text), retryAfter);
    }

    /**
     * The provider's {@code Retry-After}. The gateway's provider error has
     * no field for it and the router does not read it, so it only shows
     * in the error message.
     */
    public Failure retryAfter(Duration wait) {
        return new Failure(kind, status, latency, retryable, message, Optional.of(Durations.requireNotNegative(wait, "Retry-After")));
    }

    Duration latency() {
        return latency;
    }

    boolean isHttpStatus() {
        return kind == Kind.STATUS;
    }

    String describe() {
        return switch (kind) {
            case STATUS -> statusLine();
            case TIMEOUT -> "a timeout after " + Durations.format(latency);
            case CONNECTION_RESET -> "a connection reset";
            case MALFORMED -> "a malformed response";
        };
    }

    ProviderResponse.ProviderError toProviderError(String providerName) {
        return switch (kind) {
            case STATUS -> new ProviderResponse.ProviderError(
                    "provider_error", statusMessage(providerName), status, retryable.orElse(status == 429 || status == 503 || status == 504));
            case TIMEOUT, CONNECTION_RESET -> new ProviderResponse.ProviderError(
                    "provider_unreachable", ioMessage(providerName), 502, retryable.orElse(true));
            case MALFORMED -> new ProviderResponse.ProviderError(
                    "provider_unreachable", malformedMessage(providerName), 502, retryable.orElse(true));
        };
    }

    RuntimeException toStreamFailure(String providerName) {
        return switch (kind) {
            case STATUS -> new ProviderStreamException(
                    status, "provider_error", statusMessage(providerName), retryable.orElse(status == 429 || status >= 500));
            case TIMEOUT, CONNECTION_RESET -> new ProviderStreamException(
                    502, "provider_unreachable", ioMessage(providerName), retryable.orElse(true));
            case MALFORMED -> new MalformedStreamException(malformedMessage(providerName));
        };
    }

    RuntimeException toMidStreamFailure(String providerName) {
        return switch (kind) {
            case STATUS -> throw new IllegalStateException("an HTTP status cannot fail a stream that has started");
            case TIMEOUT, CONNECTION_RESET -> new ProviderStreamException(
                    200, "provider_error",
                    "200 OK from " + mock(providerName) + ", but response failed with cause: java.io.IOException: " + ioCause(),
                    retryable.orElse(false));
            case MALFORMED -> new MalformedStreamException(malformedMessage(providerName));
        };
    }

    private String statusLine() {
        return status + " " + REASONS.getOrDefault(status, "Error");
    }

    private String statusMessage(String providerName) {
        String detail = message.orElse("simulated by " + mock(providerName));
        String wait = retryAfter.map(duration -> " (Retry-After: " + Durations.format(duration) + ")").orElse("");
        return statusLine() + ": " + detail + wait;
    }

    private String ioMessage(String providerName) {
        return message.orElse("I/O error on POST request for " + mock(providerName) + ": " + ioCause());
    }

    private String ioCause() {
        return kind == Kind.TIMEOUT ? "Read timed out after " + Durations.format(latency) : "Connection reset";
    }

    private String malformedMessage(String providerName) {
        return message.orElse("Error while extracting response from " + mock(providerName) + ": the body is not valid JSON");
    }

    private static String mock(String providerName) {
        return "MockLlm \"" + providerName + "\"";
    }
}
