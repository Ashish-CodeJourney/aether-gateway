package com.example.support;

import com.aether.gateway.core.domain.Usage;

public record TokenUsage(int promptTokens, int completionTokens, int totalTokens) {

    static final TokenUsage NONE = new TokenUsage(0, 0, 0);

    static TokenUsage of(Usage usage) {
        return new TokenUsage(usage.promptTokens(), usage.completionTokens(), usage.totalTokens());
    }

    TokenUsage plus(TokenUsage other) {
        return new TokenUsage(
                promptTokens + other.promptTokens, completionTokens + other.completionTokens, totalTokens + other.totalTokens);
    }
}
