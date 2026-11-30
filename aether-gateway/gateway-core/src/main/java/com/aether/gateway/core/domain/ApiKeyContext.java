package com.aether.gateway.core.domain;

/** F8.1 (partial, read-only in M3): the subset of api_key columns quota enforcement needs. */
public record ApiKeyContext(
        String keyId,
        Integer rpsLimit,
        Integer concurrencyLimit,
        Long monthlyTokenBudget,
        Integer maxThinkingBudgetTokens) {

    public ApiKeyContext(String keyId, Integer rpsLimit, Integer concurrencyLimit, Long monthlyTokenBudget) {
        this(keyId, rpsLimit, concurrencyLimit, monthlyTokenBudget, null);
    }

    public void requireThinkingWithinCap(ThinkingConfig thinking) {
        if (thinking != null && maxThinkingBudgetTokens != null && thinking.exceeds(maxThinkingBudgetTokens)) {
            throw new IllegalArgumentException("thinking budget_tokens " + thinking.budgetTokens()
                    + " exceeds this API key's maximum thinking budget of " + maxThinkingBudgetTokens);
        }
    }
}
