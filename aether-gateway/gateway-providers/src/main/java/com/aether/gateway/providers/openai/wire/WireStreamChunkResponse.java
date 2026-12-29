package com.aether.gateway.providers.openai.wire;

import tools.jackson.databind.JsonNode;

import java.util.List;

/**
 * {@code usage} is only present on the extra chunk a server sends when
 * asked with {@code stream_options.include_usage}; that chunk's
 * {@code choices} is empty. {@code error} is a failure that happened after
 * the 200.
 */
public record WireStreamChunkResponse(
        String id,
        String object,
        long created,
        String model,
        List<WireStreamChoice> choices,
        WireUsage usage,
        JsonNode error) {

    public WireStreamChunkResponse(String id, String object, long created, String model, List<WireStreamChoice> choices, WireUsage usage) {
        this(id, object, created, model, choices, usage, null);
    }
}
