package com.aether.gateway.core.domain;

/** F8.1 (partial, read-only in M3): the subset of api_key columns quota enforcement needs. */
public record ApiKeyContext(
        String keyId,
        Integer rpsLimit,
        Integer concurrencyLimit,
        Long monthlyTokenBudget,
        Integer maxReasoningBudgetTokens) {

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
