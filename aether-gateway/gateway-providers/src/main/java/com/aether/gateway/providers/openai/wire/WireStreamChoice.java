package com.aether.gateway.providers.openai.wire;

import tools.jackson.databind.JsonNode;

/** {@code contentFilterResults} is Azure OpenAI's: what its filter found, by category. */
public record WireStreamChoice(int index, WireDelta delta, String finishReason, JsonNode contentFilterResults) {

    public WireStreamChoice(int index, WireDelta delta, String finishReason) {
        this(index, delta, finishReason, null);
    }
}
