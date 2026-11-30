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

    public record PromptTokensDetailsDto(int cachedTokens) {
    }
}
