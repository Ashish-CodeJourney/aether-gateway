package com.aether.gateway.providers.gemini.wire;

import tools.jackson.databind.JsonNode;
import java.util.List;

public record WireGeminiBatchEmbedResponse(List<WireGeminiEmbeddingValues> embeddings, JsonNode error) {

    public WireGeminiBatchEmbedResponse(List<WireGeminiEmbeddingValues> embeddings) {
        this(embeddings, null);
    }
}
