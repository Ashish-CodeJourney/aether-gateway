package com.example.support;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

/**
 * @param provider         the provider that wrote the final answer
 * @param model            the model that provider ran, as named in routing.yaml
 * @param llmCalls         model calls this answer took: one, plus one for each round of tool calls
 * @param usage            tokens across all of those calls
 * @param estimatedCostUsd empty when a model that was used has no entry in cost-model.yaml
 */
public record SupportAnswer(
        String answer,
        String provider,
        String model,
        int llmCalls,
        List<String> toolsUsed,
        TokenUsage usage,
        Optional<BigDecimal> estimatedCostUsd) {

    public SupportAnswer {
        toolsUsed = List.copyOf(toolsUsed);
    }
}
