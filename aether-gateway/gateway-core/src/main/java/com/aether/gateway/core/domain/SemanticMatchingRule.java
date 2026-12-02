package com.aether.gateway.core.domain;

public final class SemanticMatchingRule {

    private SemanticMatchingRule() {
    }

    public static CacheMatching effective(CacheMatching configured, ChatCompletionRequest request) {
        return request.thinking() == null ? configured : new CacheMatching.ExactOnly();
    }
}
