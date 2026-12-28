package com.aether.gateway.core.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Exact-match cache keyed by SHA-256 of (normalised messages + model + params). A request
 * carrying a {@link CacheTemplate} is keyed on (template identity, variable part) instead of its messages.
 */
public final class CacheKey {

    private CacheKey() {
    }

    public static String exactHash(ChatCompletionRequest request) {
        String canonical = canonicalize(request);
        return sha256Hex(canonical);
    }

    private static String canonicalize(ChatCompletionRequest request) {
        String toolsPart = String.join(",", request.tools());
        return "model=" + request.model()
                + ";temperature=" + request.temperature()
                + ";tools=" + toolsPart
                + ";toolChoice=" + request.toolChoice()
                + thinkingPart(request.thinking())
                + optionsPart(request.options())
                + parametersPart(request)
                + formatPart(request.responseFormat())
                + messagesPart(request);
    }

    private static String messagesPart(ChatCompletionRequest request) {
        return switch (request.cacheTemplate()) {
            case null -> ";messages=" + canonicalMessages(request.messages().stream());
            case CacheTemplate.Registered registered -> ";template=" + registeredIdentity(registered)
                    + ";variables=" + canonicalVariables(registered.variables());
            case CacheTemplate.SystemPrompt ignored -> ";template=" + systemIdentity(request)
                    + ";messages=" + canonicalMessages(request.messages().stream().filter(m -> !isSystem(m)));
        };
    }

    /** The text a semantic lookup embeds and fingerprints: only the variable part of a templated request. */
    public static String semanticText(ChatCompletionRequest request) {
        return switch (request.cacheTemplate()) {
            case null -> joinContents(request.messages().stream());
            case CacheTemplate.Registered registered -> new TreeMap<>(registered.variables()).entrySet().stream()
                    .map(e -> e.getKey() + ". " + e.getValue().strip())
                    .collect(Collectors.joining(". "));
            case CacheTemplate.SystemPrompt ignored -> joinContents(request.messages().stream().filter(m -> !isSystem(m)));
        };
    }

    /**
     * A comma-free token naming the template and its version, empty for an untemplated request. Added to
     * the semantic fingerprint so a semantic hit never crosses templates or template versions.
     */
    public static Optional<String> templateToken(ChatCompletionRequest request) {
        return switch (request.cacheTemplate()) {
            case null -> Optional.empty();
            case CacheTemplate.Registered registered -> Optional.of("template:" + sha256Hex(registeredIdentity(registered)));
            case CacheTemplate.SystemPrompt ignored -> Optional.of("template:" + systemIdentity(request));
        };
    }

    /**
     * One comma-free token per variable of a registered prompt, naming the variable and the entity/numeric
     * fingerprint of its value, so a semantic hit never moves a fact from one slot to another (from=Paris,to=London is
     * not to=Paris,from=London) while a paraphrased value with the same facts still matches.
     */
    public static java.util.Set<String> slotTokens(ChatCompletionRequest request) {
        if (!(request.cacheTemplate() instanceof CacheTemplate.Registered registered)) {
            return java.util.Set.of();
        }
        return registered.variables().entrySet().stream()
                .map(e -> "slot:" + sha256Hex(lengthPrefixed(e.getKey()) + "="
                        + String.join(",", new java.util.TreeSet<>(EntityNumericGuard.fingerprint(e.getValue())))))
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * A comma-free token for the penalties, token biases, tool-call setting and strictness of a request,
     * empty when it sets none or only the API's defaults. Added to the semantic fingerprint so a similar prompt sent with other
     * settings is not answered from the cache.
     */
    public static Optional<String> parametersToken(ChatCompletionRequest request) {
        String parameters = parametersPart(request) + (isStrict(request) ? ";temperature=" + request.temperature()
                + optionsPart(request.options()) + part("thinking", request.thinking()) : "");
        return parameters.isEmpty() ? Optional.empty() : Optional.of("params:" + sha256Hex(parameters));
    }

    private static String registeredIdentity(CacheTemplate.Registered registered) {
        return "prompt:" + lengthPrefixed(registered.promptName()) + "@" + registered.version();
    }

    private static String systemIdentity(ChatCompletionRequest request) {
        return "system:" + sha256Hex(canonicalMessages(request.messages().stream().filter(CacheKey::isSystem)));
    }

    private static String canonicalVariables(Map<String, String> variables) {
        return new TreeMap<>(variables).entrySet().stream()
                .map(e -> lengthPrefixed(e.getKey()) + "=" + lengthPrefixed(normalizeWhitespace(e.getValue())))
                .collect(Collectors.joining(","));
    }

    private static String lengthPrefixed(String value) {
        return value.length() + ":" + value;
    }

    private static boolean isSystem(ChatMessage message) {
        return "system".equals(message.role()) || "developer".equals(message.role());
    }

    private static String canonicalMessages(java.util.stream.Stream<ChatMessage> messages) {
        return messages.map(CacheKey::canonicalizeMessage).collect(Collectors.joining("|"));
    }

    private static String joinContents(java.util.stream.Stream<ChatMessage> messages) {
        return messages.map(ChatMessage::content).collect(Collectors.joining(". "));
    }

    private static String formatPart(ResponseFormat format) {
        return switch (format) {
            case ResponseFormat.Text ignored -> "";
            case ResponseFormat.JsonObject ignored -> ";format=json_object";
            case ResponseFormat.JsonSchema schema -> ";format=json_schema;name=" + schema.name() + ";strict=" + schema.strict()
                    + ";schema=" + schema.schemaJson();
        };
    }

    private static String optionsPart(GenerationOptions options) {
        boolean noneSet = options.maxTokens() == null && options.stop().isEmpty() && options.topP() == null && options.topK() == null
                && options.seed() == null;
        return noneSet ? "" : ";maxTokens=" + options.maxTokens() + ";stop=" + String.join("\u0000", options.stop())
                + ";topP=" + options.topP() + ";topK=" + options.topK() + ";seed=" + options.seed();
    }

    /**
     * Empty unless one of these asks for something other than the API's
     * default, so that every other request keeps the key it always had.
     */
    private static String parametersPart(ChatCompletionRequest request) {
        GenerationOptions options = request.options();
        return part("frequencyPenalty", ifAsked(request, RequestParameter.FREQUENCY_PENALTY, options.frequencyPenalty()))
                + part("presencePenalty", ifAsked(request, RequestParameter.PRESENCE_PENALTY, options.presencePenalty()))
                + part("logitBias", ifAsked(request, RequestParameter.LOGIT_BIAS, canonicalBiases(options.logitBias())))
                + part("parallelToolCalls", ifAsked(request, RequestParameter.PARALLEL_TOOL_CALLS, options.parallelToolCalls()))
                + part("strict", isStrict(request) ? true : null);
    }

    private static Object ifAsked(ChatCompletionRequest request, RequestParameter parameter, Object value) {
        return parameter.isAskedForBy(request) ? value : null;
    }

    private static boolean isStrict(ChatCompletionRequest request) {
        return request.options().strict() && !RequestParameter.askedForBy(request).isEmpty();
    }

    private static String part(String name, Object value) {
        return value == null ? "" : ";" + name + "=" + value;
    }

    private static String canonicalBiases(Map<String, Integer> biases) {
        return new TreeMap<>(biases).entrySet().stream()
                .filter(e -> e.getValue() != 0)
                .map(e -> lengthPrefixed(e.getKey()) + "=" + e.getValue())
                .collect(Collectors.joining(","));
    }

    private static String thinkingPart(ThinkingConfig thinking) {
        return thinking == null ? "" : ";thinkingBudget=" + thinking.budgetTokens();
    }

    private static String canonicalizeMessage(ChatMessage message) {
        String base = message.role() + ":" + normalizeWhitespace(message.content());
        if (!message.hasToolContent()) {
            return base;
        }
        String calls = message.toolCalls().stream()
                .map(call -> call.id() + "/" + call.functionName() + "/" + call.argumentsJson())
                .collect(Collectors.joining(","));
        return base + "[toolCallId=" + message.toolCallId() + ";toolCalls=" + calls + "]";
    }

    private static String normalizeWhitespace(String content) {
        return content.strip().replaceAll("\\s+", " ");
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashed);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
