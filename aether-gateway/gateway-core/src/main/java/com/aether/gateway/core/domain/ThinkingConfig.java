package com.aether.gateway.core.domain;

import java.util.Optional;

public record ThinkingConfig(int budgetTokens) {

    public static final int MIN_BUDGET_TOKENS = 1024;

    public ThinkingConfig {
        if (budgetTokens < MIN_BUDGET_TOKENS) {
            throw new IllegalArgumentException("thinking.budget_tokens must be at least " + MIN_BUDGET_TOKENS + " (got " + budgetTokens + ")");
        }
    }

    public static Optional<ThinkingConfig> fromReasoningEffort(String effort) {
        if (effort == null || "none".equals(effort)) {
            return Optional.empty();
        }
        return Optional.of(new ThinkingConfig(switch (effort) {
            case "low" -> 2048;
            case "medium" -> 8192;
            case "high" -> 16384;
            default -> throw new IllegalArgumentException("reasoning_effort must be one of none, low, medium, high (got " + effort + ")");
        }));
    }

    public boolean exceeds(int maxBudgetTokens) {
        return budgetTokens > maxBudgetTokens;
    }
}
