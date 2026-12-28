package com.aether.gateway.providers.openai.wire;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.Map;

/**
 * {@code tools} and {@code toolChoice} are raw JSON trees relayed exactly
 * as the client sent them, and omitted entirely when absent: some
 * OpenAI-compatible servers reject an explicit {@code "tools": null}.
 * {@code streamOptions} is likewise only sent on streaming requests,
 * where OpenAI rejects it otherwise.
 */
public record WireChatCompletionRequest(
        String model,
        List<WireRequestMessage> messages,
        boolean stream,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<JsonNode> tools,
        @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode toolChoice,
        @JsonInclude(JsonInclude.Include.NON_NULL) WireStreamOptions streamOptions,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reasoningEffort,
        @JsonInclude(JsonInclude.Include.NON_NULL) Double temperature,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxTokens,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer maxCompletionTokens,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> stop,
        @JsonInclude(JsonInclude.Include.NON_NULL) Double topP,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long seed,
        @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode responseFormat,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer topK,
        @JsonInclude(JsonInclude.Include.NON_NULL) Double frequencyPenalty,
        @JsonInclude(JsonInclude.Include.NON_NULL) Double presencePenalty,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Integer> logitBias,
        @JsonInclude(JsonInclude.Include.NON_NULL) Boolean parallelToolCalls,
        @JsonInclude(JsonInclude.Include.NON_NULL) Long randomSeed) {

    public WireChatCompletionRequest(
            String model, List<WireRequestMessage> messages, boolean stream, List<JsonNode> tools, JsonNode toolChoice,
            WireStreamOptions streamOptions, String reasoningEffort, Double temperature, Integer maxTokens, Integer maxCompletionTokens,
            List<String> stop, Double topP, Long seed, JsonNode responseFormat) {
        this(model, messages, stream, tools, toolChoice, streamOptions, reasoningEffort, temperature, maxTokens, maxCompletionTokens,
                stop, topP, seed, responseFormat, null, null, null, null, null, null);
    }

    public WireChatCompletionRequest withModel(String otherModel) {
        return new WireChatCompletionRequest(otherModel, messages, stream, tools, toolChoice, streamOptions, reasoningEffort, temperature,
                maxTokens, maxCompletionTokens, stop, topP, seed, responseFormat, topK, frequencyPenalty, presencePenalty, logitBias,
                parallelToolCalls, randomSeed);
    }

    /** The seed as {@code random_seed}, the name Mistral has for it. */
    public WireChatCompletionRequest withSeedAsRandomSeed() {
        return new WireChatCompletionRequest(model, messages, stream, tools, toolChoice, streamOptions, reasoningEffort, temperature,
                maxTokens, maxCompletionTokens, stop, topP, null, responseFormat, topK, frequencyPenalty, presencePenalty, logitBias,
                parallelToolCalls, seed);
    }
}
