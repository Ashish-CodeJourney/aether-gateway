package com.aether.gateway.providers.openai.wire;

public record WireUsage(int promptTokens, int completionTokens, int totalTokens, WirePromptTokensDetails promptTokensDetails) {

    public int cachedTokens() {
        return promptTokensDetails == null || promptTokensDetails.cachedTokens() == null ? 0 : promptTokensDetails.cachedTokens();
    }
}
