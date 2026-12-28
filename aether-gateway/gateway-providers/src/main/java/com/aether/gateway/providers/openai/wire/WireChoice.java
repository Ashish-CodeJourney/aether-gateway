package com.aether.gateway.providers.openai.wire;

import tools.jackson.databind.JsonNode;

/** {@code contentFilterResults} is Azure OpenAI's: what its filter found, by category. */
public record WireChoice(int index, WireChatMessage message, String finishReason, JsonNode contentFilterResults) {

    public WireChoice(int index, WireChatMessage message, String finishReason) {
        this(index, message, finishReason, null);
    }
}
