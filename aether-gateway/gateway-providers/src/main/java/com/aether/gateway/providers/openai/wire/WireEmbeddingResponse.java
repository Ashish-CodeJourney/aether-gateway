package com.aether.gateway.providers.openai.wire;

import tools.jackson.databind.JsonNode;
import java.util.List;

public record WireEmbeddingResponse(String object, List<WireEmbeddingData> data, String model, WireEmbeddingUsage usage, JsonNode error) {

    public WireEmbeddingResponse(String object, List<WireEmbeddingData> data, String model, WireEmbeddingUsage usage) {
        this(object, data, model, usage, null);
    }
}
