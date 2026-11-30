package com.aether.gateway.core.domain;

/**
 * {@code promptTokens} counts every input token, cached or not, as
 * OpenAI's {@code prompt_tokens} does; {@code cacheWriteTokens} and
 * {@code cacheReadTokens} say how many of them a provider's prompt cache
 * wrote or served, so cost can price each kind separately.
 */
public record Usage(int promptTokens, int completionTokens, int totalTokens, int cacheWriteTokens, int cacheReadTokens) {

    public Usage(int promptTokens, int completionTokens, int totalTokens) {
        this(promptTokens, completionTokens, totalTokens, 0, 0);
    }

    public static Usage of(int promptTokens, int completionTokens) {
        return new Usage(promptTokens, completionTokens, promptTokens + completionTokens);
    }

    public static Usage withCache(int uncachedInputTokens, int completionTokens, int cacheWriteTokens, int cacheReadTokens) {
        int prompt = uncachedInputTokens + cacheWriteTokens + cacheReadTokens;
        return new Usage(prompt, completionTokens, prompt + completionTokens, cacheWriteTokens, cacheReadTokens);
    }

    public int uncachedInputTokens() {
        return promptTokens - cacheWriteTokens - cacheReadTokens;
    }
}
