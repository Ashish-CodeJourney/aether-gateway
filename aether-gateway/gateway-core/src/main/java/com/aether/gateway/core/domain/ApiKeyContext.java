package com.aether.gateway.core.domain;

import java.util.List;

/** F8.1 (partial, read-only in M3): the subset of api_key columns quota enforcement and policy rules need. */
public record ApiKeyContext(
        String keyId,
        Integer rpsLimit,
        Integer concurrencyLimit,
        Long monthlyTokenBudget,
        Integer maxReasoningBudgetTokens,
        List<String> tags) {

    public ApiKeyContext {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public ApiKeyContext(String keyId, Integer rpsLimit, Integer concurrencyLimit, Long monthlyTokenBudget, Integer maxReasoningBudgetTokens) {
        this(keyId, rpsLimit, concurrencyLimit, monthlyTokenBudget, maxReasoningBudgetTokens, List.of());
    }

    public ApiKeyContext(String keyId, Integer rpsLimit, Integer concurrencyLimit, Long monthlyTokenBudget) {
        this(keyId, rpsLimit, concurrencyLimit, monthlyTokenBudget, null);
    }

    public void requireThinkingWithinCap(ThinkingConfig thinking) {
        if (thinking != null && maxReasoningBudgetTokens != null && thinking.exceeds(maxReasoningBudgetTokens)) {
            throw new IllegalArgumentException("reasoning budget of " + thinking.budgetTokens()
                    + " tokens exceeds this API key's maximum reasoning budget of " + maxReasoningBudgetTokens);
        }
    }
}
