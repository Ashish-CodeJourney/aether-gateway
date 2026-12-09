package com.aether.gateway.proxy.web;

import com.fasterxml.jackson.annotation.JsonInclude;

public record UsageDto(
        int promptTokens,
        int completionTokens,
        int totalTokens,
        @JsonInclude(JsonInclude.Include.NON_NULL) PromptTokensDetailsDto promptTokensDetails,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer cacheCreationInputTokens,
        @JsonInclude(JsonInclude.Include.NON_NULL) Integer cacheReadInputTokens) {

    public UsageDto(int promptTokens, int completionTokens, int totalTokens) {
        this(promptTokens, completionTokens, totalTokens, null, null, null);
    }

    /** The domain usage this DTO was mapped from, prompt-cache write and read tokens included. */
    public com.aether.gateway.core.domain.Usage toDomain() {
        return new com.aether.gateway.core.domain.Usage(promptTokens, completionTokens, totalTokens,
                cacheCreationInputTokens == null ? 0 : cacheCreationInputTokens,
                cacheReadInputTokens == null ? 0 : cacheReadInputTokens);
    }

    public record PromptTokensDetailsDto(int cachedTokens) {
    }
}
