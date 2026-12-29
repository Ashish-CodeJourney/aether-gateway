package com.aether.gateway.providers.openai.wire;

import tools.jackson.databind.JsonNode;

import java.util.List;

/** {@code error} stands in place of an answer when a provider fails after it has sent its 200. */
public record WireChatCompletionResponse(
        String id,
        String object,
        long created,
        String model,
        List<WireChoice> choices,
        WireUsage usage,
        JsonNode error) {

    public WireChatCompletionResponse(String id, String object, long created, String model, List<WireChoice> choices, WireUsage usage) {
        this(id, object, created, model, choices, usage, null);
    }
}
