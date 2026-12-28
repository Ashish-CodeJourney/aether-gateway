package com.aether.gateway.providers;

import com.aether.gateway.core.domain.UpstreamFailure;
import org.springframework.http.HttpHeaders;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Reads the error object a provider puts in a body. Under a 200, in the
 * middle of a stream or in place of an answer, that object is the only
 * sign of the failure, so the status comes from what it says:
 *
 * <ul>
 *   <li>a number in {@code code} (Gemini, OpenRouter);</li>
 *   <li>else a name in {@code code}, {@code type} or {@code status}
 *       (OpenAI, Anthropic, Google);</li>
 *   <li>else 500: the provider had accepted the request and then failed.</li>
 * </ul>
 */
public final class ReportedErrors {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> FILTERED = Set.of("content_filter", "content_policy_violation", "refusal");
    private static final int SERVER_ERROR = 500;

    private ReportedErrors() {
    }

    /** The failure an error object found under a 200 stands for. */
    public static UpstreamFailure under200(JsonNode error) {
        return contentFiltered(error).orElseGet(() -> {
            UpstreamFailure failure = UpstreamFailure.httpStatus(statusIn(error), messageIn(error));
            return failure.retryable()
                    ? failure.withRetryAfter(RetryHints.in(failure.httpStatus(), HttpHeaders.EMPTY, "{\"error\":" + error + "}", Instant.now()))
                    : failure;
        });
    }

    /** Whether the wire object holds an error at all; a field written as {@code null} is none. */
    public static boolean isPresent(JsonNode error) {
        return error != null && !error.isNull() && !error.isMissingNode();
    }

    /** The status a provider documents for an error it only names; 500 for a name that is not known. */
    public static int statusNamed(String name) {
        return knownStatus(name).orElse(SERVER_ERROR);
    }

    /** The content filter's verdict in the body of an error response, when that is what the error is. */
    static Optional<UpstreamFailure> contentFilteredIn(String body) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        try {
            return contentFiltered(JSON.readTree(body).path("error"));
        } catch (JacksonException notJson) {
            return Optional.empty();
        }
    }

    /** The categories a filter result object marks as filtered, such as {@code violence, self_harm}. */
    public static Optional<String> filteredCategories(JsonNode results) {
        return joined(results == null ? Stream.empty() : results.propertyStream()
                .filter(category -> category.getValue().path("filtered").asBoolean(false))
                .map(java.util.Map.Entry::getKey));
    }

    private static Optional<UpstreamFailure> contentFiltered(JsonNode error) {
        JsonNode metadata = error.path("metadata");
        Optional<String> reasons = joined(metadata.path("reasons").valueStream().map(reason -> reason.asString("")));
        boolean filtered = reasons.isPresent()
                || FILTERED.contains(error.path("code").asString(""))
                || FILTERED.contains(metadata.path("error_type").asString(""));
        return filtered
                ? Optional.of(UpstreamFailure.contentFiltered(
                        reasons.or(() -> filteredCategories(error.path("innererror").path("content_filter_result")))))
                : Optional.empty();
    }

    private static Optional<String> joined(Stream<String> names) {
        return Optional.of(names.filter(name -> !name.isBlank()).collect(Collectors.joining(", "))).filter(text -> !text.isEmpty());
    }

    private static int statusIn(JsonNode error) {
        return Stream.<Function<JsonNode, Optional<Integer>>>of(
                        node -> errorStatus(node.path("code").asInt(0)),
                        node -> knownStatus(node.path("code").asString("")),
                        node -> knownStatus(node.path("type").asString("")),
                        node -> knownStatus(node.path("status").asString("")))
                .flatMap(reading -> reading.apply(error).stream())
                .findFirst()
                .orElse(SERVER_ERROR);
    }

    private static Optional<Integer> errorStatus(int code) {
        return code >= 400 && code <= 599 ? Optional.of(code) : Optional.empty();
    }

    private static Optional<Integer> knownStatus(String name) {
        return Optional.ofNullable(switch (name.toLowerCase(Locale.ROOT)) {
            case "invalid_request_error", "invalid_argument", "context_length_exceeded" -> 400;
            case "authentication_error", "invalid_api_key", "unauthenticated" -> 401;
            case "permission_error", "permission_denied" -> 403;
            case "not_found_error", "model_not_found", "not_found" -> 404;
            case "request_too_large" -> 413;
            case "rate_limit_error", "rate_limit_exceeded", "insufficient_quota", "resource_exhausted" -> 429;
            case "service_unavailable", "unavailable" -> 503;
            case "timeout_error", "deadline_exceeded" -> 504;
            case "overloaded_error" -> 529;
            default -> null;
        });
    }

    private static String messageIn(JsonNode error) {
        return Stream.of(error.asString(""), error.path("message").asString(""))
                .filter(message -> !message.isBlank())
                .findFirst()
                .orElse("The provider reported an error without a message");
    }
}
