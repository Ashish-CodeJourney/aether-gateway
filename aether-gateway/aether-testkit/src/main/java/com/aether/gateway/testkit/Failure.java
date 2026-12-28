package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.Usage;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * A provider failure to simulate. Each one is turned into exactly what a
 * real adapter hands the router for the same fault, so retries, failover
 * and circuit breakers react as they do in production. The classification
 * is the gateway's own ({@link UpstreamFailure}), the same for every
 * provider and for a chat call, a stream and an embeddings call:
 *
 * <ul>
 *   <li>an HTTP status becomes a {@code provider_error} carrying that
 *       status: retryable for 408, 429 and every 5xx, terminal for any
 *       other 4xx.</li>
 *   <li>a 401 or 403 becomes {@code provider_auth_failed}: the next
 *       provider is tried at once, never the same one again.</li>
 *   <li>content the provider's filter blocked becomes a terminal
 *       {@code content_filtered} (400).</li>
 *   <li>a timeout becomes a retryable {@code provider_timeout} (504).</li>
 *   <li>a connection reset becomes a retryable
 *       {@code provider_unreachable} (502) before any response, and a
 *       retryable {@code provider_connection_lost} (502) once a stream
 *       has started.</li>
 *   <li>a malformed response becomes a retryable
 *       {@code provider_invalid_response} (502).</li>
 * </ul>
 *
 * A retryable failure fails over when it happens before the first chunk
 * of a stream; after it, the caller gets the error.
 *
 * Instances are immutable; every modifier returns a new one.
 */
public final class Failure {

    private enum Kind {
        STATUS, REPORTED_IN_STREAM, FILTERED, TIMEOUT, CONNECTION_RESET, INCOMPLETE, MALFORMED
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
            Map.entry(499, "Client Closed Request"),
            Map.entry(529, "Overloaded"));

    private final Kind kind;
    private final int status;
    private final Duration latency;
    private final Optional<Boolean> retryable;
    private final Optional<String> message;
    private final Optional<Duration> retryAfter;
    private final Optional<Usage> usage;

    private Failure(Kind kind, int status, Duration latency, Optional<Boolean> retryable, Optional<String> message,
                    Optional<Duration> retryAfter, Optional<Usage> usage) {
        this.kind = kind;
        this.status = status;
        this.latency = latency;
        this.retryable = retryable;
        this.message = message;
        this.retryAfter = retryAfter;
        this.usage = usage;
    }

    private static Failure of(Kind kind, int status, Duration latency) {
        return new Failure(kind, status, latency, Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    /** HTTP 429. */
    public static Failure rateLimited() {
        return status(429);
    }

    /** HTTP 429 with a {@code Retry-After} of {@code wait}. See {@link #retryAfter}. */
    public static Failure rateLimited(Duration wait) {
        return rateLimited().retryAfter(wait);
    }

    /** HTTP 500. Retryable, like every 5xx. */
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

    /**
     * HTTP 401: the provider refuses the gateway's credentials. The next
     * provider is tried and this one is not asked again for the request.
     */
    public static Failure credentialsRefused() {
        return status(401);
    }

    /** The provider's content filter blocks the request or the answer. No other provider is tried. */
    public static Failure contentFiltered() {
        return of(Kind.FILTERED, 400, Duration.ZERO);
    }

    /** As {@link #contentFiltered()}, with what the provider says it found, such as {@code violence}. */
    public static Failure contentFiltered(String category) {
        return contentFiltered().message(category);
    }

    /**
     * The provider has answered 200 and then reports an error in its
     * answer, the way each provider's stream format does. The error is
     * the one {@code httpStatus} (400 to 599) stands for. Unlike
     * {@link #status} it can also happen after the first chunk.
     */
    public static Failure errorInStream(int httpStatus) {
        return of(Kind.REPORTED_IN_STREAM, status(httpStatus).status, Duration.ZERO);
    }

    /** The stream ends normally, but before the provider said that the answer was complete. See {@link Streaming#truncateAfter}. */
    static Failure incompleteStream() {
        return of(Kind.INCOMPLETE, 502, Duration.ZERO);
    }

    /** The provider does not answer; the call gives up after {@code after}, which passes on the virtual clock. */
    public static Failure timeout(Duration after) {
        return of(Kind.TIMEOUT, 504, Durations.requireNotNegative(after, "a timeout"));
    }

    /** The connection is refused or reset before any response arrives. */
    public static Failure connectionReset() {
        return of(Kind.CONNECTION_RESET, 502, Duration.ZERO);
    }

    /** The provider answers 200 with a body, or a stream chunk, that cannot be parsed. */
    public static Failure malformedResponse() {
        return of(Kind.MALFORMED, 502, Duration.ZERO);
    }

    /** Time that passes on the virtual clock before the failure happens. */
    public Failure after(Duration delay) {
        return new Failure(kind, status, Durations.requireNotNegative(delay, "a delay"), retryable, message, retryAfter, usage);
    }

    /**
     * Overrides the adapter's retryable flag, the way an adapter marks a
     * terminal status retryable for a signal of its own provider (a 409
     * while a model is still loading, for example). The router fails over
     * when the flag is set or the status is one the shared rule retries,
     * so {@code retryable(false)} does not make a 503 terminal.
     */
    public Failure retryable(boolean isRetryable) {
        return new Failure(kind, status, latency, Optional.of(isRetryable), message, retryAfter, usage);
    }

    /** Replaces the default error text. */
    public Failure message(String text) {
        return new Failure(kind, status, latency, retryable, Optional.of(text), retryAfter, usage);
    }

    /**
     * How long the provider asks to be left alone, as a real one does with
     * a {@code Retry-After} header. If the gateway can call no other
     * provider it waits that long, on the virtual clock, and asks again;
     * until then its other calls try the provider last; and if no provider can serve the call,
     * its error carries the wait. As with a real adapter, a failure that
     * is not retryable carries none.
     */
    public Failure retryAfter(Duration wait) {
        return new Failure(kind, status, latency, retryable, message, Optional.of(Durations.requireNotNegative(wait, "Retry-After")), usage);
    }

    /**
     * The tokens a provider reports for an answer its content filter
     * blocked. The gateway charges them to the caller, as it does for a
     * real provider; without them such a call costs nothing.
     */
    public Failure reportingUsage(int promptTokens, int completionTokens) {
        if (kind != Kind.FILTERED) {
            throw new IllegalStateException("only a blocked answer can report usage, not " + describe());
        }
        return new Failure(kind, status, latency, retryable, message, retryAfter, Optional.of(Usage.of(promptTokens, completionTokens)));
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
            case REPORTED_IN_STREAM -> "an error in its answer: " + statusLine();
            case FILTERED -> "content blocked by its filter" + message.map(category -> ": " + category).orElse("");
            case INCOMPLETE -> "a stream that ends too early";
            case TIMEOUT -> "a timeout after " + Durations.format(latency);
            case CONNECTION_RESET -> "a connection reset";
            case MALFORMED -> "a malformed response";
        };
    }

    ProviderResponse.ProviderError toProviderError(String providerName) {
        return beforeAnyResponse(providerName).asProviderError();
    }

    RuntimeException toStreamFailure(String providerName) {
        return beforeAnyResponse(providerName).asStreamException();
    }

    RuntimeException toMidStreamFailure(String providerName) {
        return flagged(switch (kind) {
            case STATUS -> throw new IllegalStateException("an HTTP status cannot fail a stream that has started");
            case REPORTED_IN_STREAM, FILTERED -> reported(providerName);
            case INCOMPLETE -> UpstreamFailure.connectionLost(message.orElse("The provider's stream ended before the answer was complete"));
            case TIMEOUT -> UpstreamFailure.timedOut(lostMessage(providerName));
            case CONNECTION_RESET -> UpstreamFailure.connectionLost(lostMessage(providerName));
            case MALFORMED -> UpstreamFailure.invalidResponse(malformedMessage(providerName));
        }).asStreamException();
    }

    private UpstreamFailure beforeAnyResponse(String providerName) {
        return flagged(switch (kind) {
            case STATUS, REPORTED_IN_STREAM, FILTERED -> reported(providerName);
            case INCOMPLETE -> UpstreamFailure.invalidResponse(message.orElse("The provider ended the stream without sending anything"));
            case TIMEOUT -> UpstreamFailure.timedOut(ioMessage(providerName));
            case CONNECTION_RESET -> UpstreamFailure.unreachable(ioMessage(providerName));
            case MALFORMED -> UpstreamFailure.invalidResponse(malformedMessage(providerName));
        });
    }

    private UpstreamFailure reported(String providerName) {
        return kind == Kind.FILTERED
                ? UpstreamFailure.contentFiltered(message).withUsage(usage)
                : UpstreamFailure.httpStatus(status, statusMessage(providerName));
    }

    private UpstreamFailure flagged(UpstreamFailure classified) {
        UpstreamFailure marked = retryable
                .map(flag -> new UpstreamFailure(classified.httpStatus(), classified.errorCode(), classified.message(), flag))
                .orElse(classified);
        return marked.retryable() ? marked.withRetryAfter(retryAfter) : marked;
    }

    private String lostMessage(String providerName) {
        return message.orElse("200 OK from " + mock(providerName) + ", but response failed with cause: java.io.IOException: " + ioCause());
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
