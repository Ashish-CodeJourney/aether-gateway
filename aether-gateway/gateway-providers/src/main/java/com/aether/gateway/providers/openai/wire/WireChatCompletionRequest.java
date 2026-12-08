package com.aether.gateway.providers.openai.wire;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;

import java.util.List;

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
        @JsonInclude(JsonInclude.Include.NON_NULL) JsonNode responseFormat) {
}
