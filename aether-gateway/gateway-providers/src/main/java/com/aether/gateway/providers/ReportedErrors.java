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
        int status = statusIn(error);
        JsonNode body = JSON.createObjectNode().set("error", error);
        return contentFiltered(error)
                .or(() -> RefusedKeys.in(status, HttpHeaders.EMPTY, body))
                .orElseGet(() -> {
                    UpstreamFailure failure = UpstreamFailure.httpStatus(status, messageIn(error));
                    return failure.retryable()
                            ? failure.withRetryAfter(RetryHints.in(status, HttpHeaders.EMPTY, body.toString(), Instant.now()))
                            : failure;
                });
    }

    /** Whether the wire object holds an error at all. A field that says nothing, such as {@code null}, {@code ""} or {@code {}}, is none. */
    public static boolean isPresent(JsonNode error) {
        return error != null && (error.isString() ? !error.asString().isBlank() : error.isObject() && !error.isEmpty());
    }

    /** For an adapter to call with the {@code error} field of a 200's body before it reads the answer. */
    public static void requireNone(JsonNode error) {
        if (isPresent(error)) {
            throw under200(error).asStreamException();
        }
    }

    /** {@link #requireNone} for the whole body of an AWS service, which may name its error in {@code __type} instead. */
    public static void requireNoneInAwsBody(JsonNode body) {
        requireNone(body.path("error"));
        AwsErrors.nameIn(body).ifPresent(name -> requireNone(JSON.createObjectNode()
                .put("type", name)
                .put("message", body.path("message").asString(""))));
    }

    /** The status a provider documents for an error it only names; 500 for a name that is not known. */
    public static int statusNamed(String name) {
        return knownStatus(name).orElse(SERVER_ERROR);
    }

    /**
     * The object with the error in it, from the body of an error response.
     * Google wraps it in an array when a stream was asked for, and so may a
     * proxy in front of any provider: the first element with an error
     * counts. Empty when the body is not JSON.
     */
    static JsonNode bodyOf(String body) {
        try {
            return body == null || body.isBlank() ? JSON.createObjectNode() : withoutArray(JSON.readTree(body));
        } catch (JacksonException notJson) {
            return JSON.createObjectNode();
        }
    }

    private static JsonNode withoutArray(JsonNode root) {
        return !root.isArray() ? root : root.valueStream()
                .filter(element -> element.has("error"))
                .findFirst()
                .orElseGet(() -> root.path(0));
    }

    /** The content filter's verdict in the body of an error response, when that is what the error is. */
    static Optional<UpstreamFailure> contentFilteredIn(JsonNode body) {
        return contentFiltered(body.path("error"));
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
        return RefusedKeys.statusNamed(name).or(() -> Optional.ofNullable(switch (name.toLowerCase(Locale.ROOT)) {
            case "invalid_request_error", "invalid_argument", "context_length_exceeded", "validationexception" -> 400;
            case "permission_error", "permission_denied", "accessdeniedexception" -> 403;
            case "not_found_error", "model_not_found", "not_found", "resourcenotfoundexception" -> 404;
            case "modeltimeoutexception" -> 408;
            case "request_too_large" -> 413;
            case "rate_limit_error", "rate_limit_exceeded", "insufficient_quota", "resource_exhausted", "throttlingexception",
                 "modelnotreadyexception" -> 429;
            case "service_unavailable", "unavailable", "serviceunavailableexception" -> 503;
            case "timeout_error", "deadline_exceeded" -> 504;
            case "overloaded_error" -> 529;
            default -> null;
        }));
    }

    private static String messageIn(JsonNode error) {
        return Stream.of(error.asString(""), error.path("message").asString(""))
                .filter(message -> !message.isBlank())
                .findFirst()
                .orElse("The provider reported an error without a message");
    }
}
