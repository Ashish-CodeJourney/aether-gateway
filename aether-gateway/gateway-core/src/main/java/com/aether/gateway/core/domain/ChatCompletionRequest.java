package com.aether.gateway.core.domain;

import java.util.List;

/**
 * {@code tools} holds each OpenAI-format tool definition, and
 * {@code toolChoice} the {@code tool_choice} value, as opaque JSON text:
 * this project relays tool calling rather than executing it, and keeping
 * the JSON-schema payloads unparsed means gateway-core needs no JSON
 * library and an adapter that passes them through can do so verbatim.
 * Adapters that must translate them (e.g. Anthropic) parse them at the
 * edge.
 */
public record ChatCompletionRequest(
        String model, List<ChatMessage> messages, boolean stream, Double temperature, List<String> tools, String toolChoice,
        ThinkingConfig thinking, GenerationOptions options, ResponseFormat responseFormat, RequestAttribution attribution,
        List<String> toolResultFlags, CacheTemplate cacheTemplate) {

    /** F9.4: bounds a conversation's length so an unbounded message array can't be used to exhaust memory/CPU per request. */
    public static final int MAX_MESSAGES = 100;

    public ChatCompletionRequest {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (messages == null || messages.isEmpty()) {
            throw new IllegalArgumentException("messages must not be empty");
        }
        if (messages.size() > MAX_MESSAGES) {
            throw new IllegalArgumentException("messages must not exceed " + MAX_MESSAGES + " (got " + messages.size() + ")");
        }
        messages = List.copyOf(messages);
        tools = tools == null ? List.of() : List.copyOf(tools);
        options = options == null ? GenerationOptions.NONE : options;
        responseFormat = responseFormat == null ? ResponseFormat.TEXT : responseFormat;
        attribution = attribution == null ? RequestAttribution.NONE : attribution;
        toolResultFlags = toolResultFlags == null ? List.of() : List.copyOf(toolResultFlags);
    }

    public ChatCompletionRequest(
            String model, List<ChatMessage> messages, boolean stream, Double temperature, List<String> tools, String toolChoice,
            ThinkingConfig thinking, GenerationOptions options, ResponseFormat responseFormat, RequestAttribution attribution) {
        this(model, messages, stream, temperature, tools, toolChoice, thinking, options, responseFormat, attribution, List.of());
    }

    public ChatCompletionRequest(
            String model, List<ChatMessage> messages, boolean stream, Double temperature, List<String> tools, String toolChoice,
            ThinkingConfig thinking, GenerationOptions options, ResponseFormat responseFormat, RequestAttribution attribution,
            List<String> toolResultFlags) {
        this(model, messages, stream, temperature, tools, toolChoice, thinking, options, responseFormat, attribution, toolResultFlags, null);
    }

    public ChatCompletionRequest(
            String model, List<ChatMessage> messages, boolean stream, Double temperature, List<String> tools, String toolChoice,
            ThinkingConfig thinking, GenerationOptions options, ResponseFormat responseFormat) {
        this(model, messages, stream, temperature, tools, toolChoice, thinking, options, responseFormat, RequestAttribution.NONE);
    }

    public ChatCompletionRequest(
            String model, List<ChatMessage> messages, boolean stream, Double temperature, List<String> tools, String toolChoice,
            ThinkingConfig thinking, GenerationOptions options) {
        this(model, messages, stream, temperature, tools, toolChoice, thinking, options, ResponseFormat.TEXT);
    }

    public ChatCompletionRequest(
            String model, List<ChatMessage> messages, boolean stream, Double temperature, List<String> tools, String toolChoice,
            ThinkingConfig thinking) {
        this(model, messages, stream, temperature, tools, toolChoice, thinking, GenerationOptions.NONE, ResponseFormat.TEXT);
    }

    public ChatCompletionRequest(
            String model, List<ChatMessage> messages, boolean stream, Double temperature, List<String> tools, String toolChoice) {
        this(model, messages, stream, temperature, tools, toolChoice, null);
    }

    public ChatCompletionRequest(String model, List<ChatMessage> messages, boolean stream, Double temperature, List<String> tools) {
        this(model, messages, stream, temperature, tools, null);
    }

    public ChatCompletionRequest(String model, List<ChatMessage> messages, boolean stream) {
        this(model, messages, stream, null, null, null);
    }

    public ChatCompletionRequest withModel(String upstreamModel) {
        return new ChatCompletionRequest(upstreamModel, messages, stream, temperature, tools, toolChoice, thinking, options, responseFormat, attribution,
                toolResultFlags, cacheTemplate);
    }

    /** Issue #109: the same request, attributed to an end customer and product feature for cost reporting. */
    public ChatCompletionRequest withAttribution(RequestAttribution requestAttribution) {
        return new ChatCompletionRequest(model, messages, stream, temperature, tools, toolChoice, thinking, options, responseFormat, requestAttribution,
                toolResultFlags, cacheTemplate);
    }

    /** Issue #31: the same request, noting the injection rules its tool results matched so the request log can record them. */
    public ChatCompletionRequest withToolResultFlags(List<String> rules) {
        return new ChatCompletionRequest(model, messages, stream, temperature, tools, toolChoice, thinking, options, responseFormat, attribution, rules, cacheTemplate);
    }

    /** Issue #32: the same request with the parameters a policy force rule sets; unset values keep the client's. */
    public ChatCompletionRequest withForced(com.aether.gateway.core.domain.policy.ForcedParameters forced) {
        if (forced.isEmpty()) {
            return this;
        }
        var forcedOptions = new GenerationOptions(
                forced.maxTokens() != null ? forced.maxTokens() : options.maxTokens(), options.stop(),
                forced.topP() != null ? forced.topP() : options.topP(), options.topK(), options.seed());
        return new ChatCompletionRequest(model, messages, stream, forced.temperature() != null ? forced.temperature() : temperature,
                tools, toolChoice, thinking, forcedOptions, responseFormat, attribution, toolResultFlags, cacheTemplate);
    }

    /** Issue #112: the same request, cached on (template, variable part) instead of its full rendered text; null clears it. */
    public ChatCompletionRequest withCacheTemplate(CacheTemplate template) {
        return new ChatCompletionRequest(model, messages, stream, temperature, tools, toolChoice, thinking, options, responseFormat, attribution, toolResultFlags, template);
    }

    public boolean usesTools() {
        return !tools.isEmpty() || messages.stream().anyMatch(ChatMessage::hasToolContent);
    }
}
