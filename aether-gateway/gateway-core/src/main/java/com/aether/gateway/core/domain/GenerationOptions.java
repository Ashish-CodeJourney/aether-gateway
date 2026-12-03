package com.aether.gateway.core.domain;

import java.util.List;

public record GenerationOptions(Integer maxTokens, List<String> stop, Double topP, Integer topK, Long seed) {

    public static final GenerationOptions NONE = new GenerationOptions(null, List.of(), null, null, null);

    public GenerationOptions {
        if (maxTokens != null && maxTokens < 1) {
            throw new IllegalArgumentException("max_tokens must be at least 1 (got " + maxTokens + ")");
        }
        if (topP != null && (topP < 0 || topP > 1)) {
            throw new IllegalArgumentException("top_p must be between 0 and 1 (got " + topP + ")");
        }
        if (topK != null && topK < 1) {
            throw new IllegalArgumentException("top_k must be at least 1 (got " + topK + ")");
        }
        stop = stop == null ? List.of() : List.copyOf(stop);
    }

    public boolean isEmpty() {
        return equals(NONE);
    }
}
