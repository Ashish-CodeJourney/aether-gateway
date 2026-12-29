package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.UpstreamFailure;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The one place a failed upstream call is turned into an
 * {@link UpstreamFailure}, used by every adapter for chat, streaming and
 * embeddings. An adapter wraps its HTTP call and the reading of the
 * answer in one {@code try} and hands whatever was thrown to
 * {@link #classify}, so no adapter decides for itself which failures are
 * retryable and nothing untyped leaves it.
 *
 * <p>The classification is by what happened, not by which HTTP client
 * reported it:
 *
 * <ul>
 *   <li>the provider answered with an error status: that status, retryable
 *       by {@link com.aether.gateway.core.domain.FailureClassifier}, with the
 *       wait the provider asked for when it is retryable;</li>
 *   <li>its content filter blocked the request: {@code 400 content_filtered}, never retried elsewhere;</li>
 *   <li>it refused the credentials (401, 403, or a 400 that says so): {@code provider_auth_failed}, retryable with another provider;</li>
 *   <li>no answer in time: {@code 504 provider_timeout};</li>
 *   <li>no connection (refused, or not made within the connect limit), or it closed before any answer:
 *       {@code 502 provider_unreachable};</li>
 *   <li>the connection broke while the answer was being read: {@code 502 provider_connection_lost};</li>
 *   <li>an answer that is empty or not in the provider's format: {@code 502 provider_invalid_response}.</li>
 * </ul>
 */
public final class UpstreamFailures {

    /** Statuses a provider also uses for blocked content or a refused key, which only the body tells. */
    private static final Set<Integer> MAY_BE_ABOUT_SOMETHING_ELSE = Set.of(400, 401, 403);

    private UpstreamFailures() {
    }

    public static UpstreamFailure classify(Throwable failure) {
        if (failure instanceof ProviderStreamException alreadyClassified) {
            return UpstreamFailure.from(alreadyClassified);
        }
        if (failure instanceof RestClientResponseException response) {
            return answeredWith(response.getStatusCode().value(), response.getMessage(), response.getResponseHeaders(), response::getResponseBodyAsString);
        }
        if (failure instanceof WebClientResponseException response && response.getStatusCode().isError()) {
            return answeredWith(response.getStatusCode().value(), response.getMessage(), response.getHeaders(), response::getResponseBodyAsString);
        }
        if (causes(failure).anyMatch(UpstreamFailures::isConnectTimeout)) {
            return UpstreamFailure.unreachable("Could not connect to the provider in time: " + detail(failure));
        }
        if (causes(failure).anyMatch(UpstreamFailures::isTimeout)) {
            return UpstreamFailure.timedOut("The provider did not answer in time: " + detail(failure));
        }
        if (failure instanceof ResourceAccessException || failure instanceof WebClientRequestException) {
            return UpstreamFailure.unreachable(failure.getMessage());
        }
        if (failure instanceof UnusableResponseException unusable) {
            return UpstreamFailure.invalidResponse(unusable.getMessage());
        }
        if (causes(failure).anyMatch(IOException.class::isInstance)) {
            return UpstreamFailure.connectionLost("The connection to the provider was lost while reading its response: " + detail(failure));
        }
        return UpstreamFailure.invalidResponse("The provider's response could not be read: " + detail(failure));
    }

    /** A wait the provider asks for belongs to a failure that may pass; on any other it means nothing. */
    private static UpstreamFailure answeredWith(int status, String message, HttpHeaders headers, Supplier<String> body) {
        HttpHeaders sent = headers == null ? HttpHeaders.EMPTY : headers;
        if (MAY_BE_ABOUT_SOMETHING_ELSE.contains(status)) {
            JsonNode error = ReportedErrors.bodyOf(body.get());
            Optional<UpstreamFailure> recognised = ReportedErrors.contentFilteredIn(error).or(() -> RefusedKeys.in(status, sent, error));
            if (recognised.isPresent()) {
                return recognised.get();
            }
        }
        UpstreamFailure failure = UpstreamFailure.httpStatus(status, message);
        return failure.retryable()
                ? failure.withRetryAfter(RetryHints.in(status, sent, body.get(), Instant.now()))
                : failure;
    }

    /** The body of a successful response, which a provider must not leave empty. */
    public static <T> T requireBody(T body) {
        if (body == null) {
            throw unusable("The provider answered with an empty body");
        }
        return body;
    }

    /** For an adapter to throw when a successful response is not in its provider's format. */
    public static RuntimeException unusable(String reason) {
        return new UnusableResponseException(reason);
    }

    /** A completion has at least one choice; a response without one is not an answer. */
    public static ProviderResponse.Completion completion(ChatCompletionResponse response) {
        if (requireBody(response).choices() == null || response.choices().isEmpty()) {
            throw unusable("The provider's response has no choices");
        }
        return new ProviderResponse.Completion(response);
    }

    /** An embeddings response has at least one embedding, since a request has at least one input. */
    public static EmbeddingOutcome.Success embeddings(EmbeddingResponse response) {
        if (requireBody(response).data() == null || response.data().isEmpty()) {
            throw unusable("The provider's response has no embeddings");
        }
        return new EmbeddingOutcome.Success(response);
    }

    /**
     * By name rather than by type, so a timeout is recognised whichever
     * HTTP client is on the classpath (the JDK's, Reactor Netty's, a
     * Reactor {@code timeout} operator) without depending on any of them.
     */
    private static boolean isTimeout(Throwable cause) {
        return cause.getClass().getSimpleName().endsWith("TimeoutException");
    }

    /**
     * A connection that was never made is a provider that cannot be
     * reached, not one that is slow to answer. By name for
     * the same reason: the JDK's {@code HttpConnectTimeoutException} and
     * Netty's {@code ConnectTimeoutException} both match.
     */
    private static boolean isConnectTimeout(Throwable cause) {
        return cause.getClass().getSimpleName().endsWith("ConnectTimeoutException");
    }

    private static Stream<Throwable> causes(Throwable failure) {
        return Stream.iterate(failure, cause -> cause != null, Throwable::getCause).limit(20);
    }

    private static String detail(Throwable failure) {
        Throwable deepest = causes(failure).reduce(failure, (outer, inner) -> inner);
        return Optional.ofNullable(deepest.getMessage())
                .map(message -> deepest.getClass().getSimpleName() + ": " + message)
                .orElseGet(() -> deepest.getClass().getSimpleName());
    }

    private static final class UnusableResponseException extends RuntimeException {

        UnusableResponseException(String reason) {
            super(reason);
        }
    }
}
