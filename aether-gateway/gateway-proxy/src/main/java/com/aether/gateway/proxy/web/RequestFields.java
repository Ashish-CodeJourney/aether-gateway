package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.RequestParameter;
import tools.jackson.databind.JsonNode;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What becomes of the fields of a request that the gateway does not carry
 * to a provider. Most are left out and named in
 * {@value #IGNORED_HEADER}; the few that change what the answer means, in
 * a way the caller could not see from the answer, refuse the request. The
 * parameters the gateway does carry are answered for by each provider,
 * see {@link RequestParameter}.
 */
public final class RequestFields {

    public static final String IGNORED_HEADER = "X-Aether-Ignored-Parameters";
    public static final String STRICT_HEADER = "X-Aether-Strict-Parameters";
    public static final String WRONG_TYPE = "A field of the request has a value of the wrong type, such as an object in place of a string.";
    public static final String UNSUPPORTED = "unsupported_parameter";

    private static final Set<String> REFUSED = Set.of("n", "logprobs", "top_logprobs", "functions", "function_call", "audio", "modalities");
    private static final Set<String> HONOURED_BY_THE_GATEWAY = Set.of("stream_options");
    /** The value of each field that asks for nothing beyond what a request without it gets. */
    private static final Map<String, Set<String>> DEFAULTS = Map.of(
            "logprobs", Set.of("false"),
            "function_call", Set.of("\"none\"", "\"auto\""),
            "modalities", Set.of("[\"text\"]"),
            "store", Set.of("false"),
            "background", Set.of("false"),
            "service_tier", Set.of("\"auto\""),
            "truncation", Set.of("\"disabled\""));
    private static final Map<String, Double> NUMERIC_DEFAULTS = Map.of("n", 1.0, "top_logprobs", 0.0);
    private static final Pattern PRINTABLE_NAME = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
    private static final int MOST_NAMES = 20;

    private RequestFields() {
    }

    /** Fields without which the answer would not be the one asked for, in alphabetical order. */
    public static List<String> refused(ChatCompletionRequestDto request) {
        return askedFor(request).filter(REFUSED::contains).sorted().toList();
    }

    /** Fields the request sets and no provider is sent, in alphabetical order. */
    public static List<String> ignored(ChatCompletionRequestDto request) {
        Stream<String> thinking = hasUnknownThinking(request.thinking()) ? Stream.of("thinking") : Stream.empty();
        return Stream.concat(askedFor(request), thinking)
                .filter(Predicate.not(REFUSED::contains))
                .filter(Predicate.not(HONOURED_BY_THE_GATEWAY::contains))
                .map(name -> PRINTABLE_NAME.matcher(name).matches() ? name : "unnamed_field")
                .distinct().sorted().toList();
    }

    /**
     * The value of {@value #IGNORED_HEADER}, or null when nothing was
     * ignored. A request may hold any number of unknown fields, so only
     * the first {@value #MOST_NAMES} of those are named.
     */
    public static String header(Collection<String> parameters, Collection<String> fields) {
        List<String> named = fields.stream().filter(Predicate.not(parameters::contains)).distinct().sorted().toList();
        TreeSet<String> names = new TreeSet<>(parameters);
        named.stream().limit(MOST_NAMES).forEach(names::add);
        if (names.isEmpty()) {
            return null;
        }
        String rest = named.size() > MOST_NAMES ? ",and_" + (named.size() - MOST_NAMES) + "_more" : "";
        return String.join(",", names) + rest;
    }

    /** Whether {@value #STRICT_HEADER} asks for a refusal in place of an ignored parameter. */
    public static boolean strict(String header) {
        if (header == null || "false".equalsIgnoreCase(header.trim())) {
            return false;
        }
        if ("true".equalsIgnoreCase(header.trim())) {
            return true;
        }
        throw new IllegalArgumentException(STRICT_HEADER + " must be true or false");
    }

    public static String refusal(List<String> fields, String model, Collection<String> providers) {
        return "The gateway cannot ask any provider of model '" + model + "'" + among(providers) + " for " + quoted(fields)
                + ", and an answer without it would not be the one asked for. Remove it from the request.";
    }

    public static String strictRefusal(Collection<String> fields) {
        return "Strict parameters: the gateway does not send " + quoted(fields) + " to any provider";
    }

    public static String strictRefusal(Collection<String> parameters, String provider) {
        return "Strict parameters: provider " + provider + " does not support " + quoted(parameters) + " as asked";
    }

    private static String among(Collection<String> providers) {
        return providers.isEmpty() ? "" : " (" + String.join(", ", providers) + ")";
    }

    private static String quoted(Collection<String> names) {
        return names.stream().limit(MOST_NAMES).map(name -> "'" + name + "'").collect(Collectors.joining(", "));
    }

    private static Stream<String> askedFor(ChatCompletionRequestDto request) {
        return request.otherFields().entrySet().stream()
                .filter(field -> asksForSomething(field.getKey(), field.getValue()))
                .map(Map.Entry::getKey);
    }

    private static boolean asksForSomething(String name, JsonNode value) {
        if (value == null || value.isNull() || value.isContainer() && value.isEmpty()) {
            return false;
        }
        if (value.isNumber() && NUMERIC_DEFAULTS.containsKey(name)) {
            return value.asDouble(Double.NaN) != NUMERIC_DEFAULTS.get(name);
        }
        return !DEFAULTS.getOrDefault(name, Set.of()).contains(value.toString());
    }

    /** Only a fixed budget is carried; {@code disabled} is what a request without the field gets. */
    private static boolean hasUnknownThinking(JsonNode thinking) {
        return thinking != null && !thinking.isNull() && !Set.of("enabled", "disabled").contains(thinking.path("type").asString(""));
    }
}
