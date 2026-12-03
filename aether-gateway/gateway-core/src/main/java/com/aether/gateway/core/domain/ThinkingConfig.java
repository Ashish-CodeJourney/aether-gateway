package com.aether.gateway.core.domain;

import java.util.Optional;

public record ThinkingConfig(int budgetTokens) {

    public static final int MIN_BUDGET_TOKENS = 1024;
    private static final int LOW_BUDGET = 2048;
    private static final int MEDIUM_BUDGET = 8192;
    private static final int HIGH_BUDGET = 16384;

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
            case "low" -> LOW_BUDGET;
            case "medium" -> MEDIUM_BUDGET;
            case "high" -> HIGH_BUDGET;
            default -> throw new IllegalArgumentException("reasoning_effort must be one of none, low, medium, high (got " + effort + ")");
        }));
    }

    public String effort() {
        if (budgetTokens <= LOW_BUDGET) {
            return "low";
        }
        return budgetTokens <= MEDIUM_BUDGET ? "medium" : "high";
    }

    public boolean exceeds(int maxBudgetTokens) {
        return budgetTokens > maxBudgetTokens;
    }
}
