package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.math.MathContext;

/**
 * Pure cost-model math, no I/O. The same calculation serves
 * both {@code cost_usd} (actual tokens from a completed provider call)
 * and {@code cache_savings_usd} (estimated tokens a cache hit avoided) -
 * the two differ only in which token counts the caller passes in, since
 * savings are defined as "what the request would have cost."
 */
public final class CostCalculator {

    private static final BigDecimal ONE_MILLION = BigDecimal.valueOf(1_000_000);

    private CostCalculator() {
    }

    public static BigDecimal costUsd(ModelPricing pricing, long inputTokens, long outputTokens) {
        return priced(pricing.inputPricePerMillion(), inputTokens).add(priced(pricing.outputPricePerMillion(), outputTokens));
    }

    public static BigDecimal costUsd(ModelPricing pricing, Usage usage) {
        return costUsd(pricing, usage.uncachedInputTokens(), usage.completionTokens())
                .add(priced(pricing.cacheWritePricePerMillion(), usage.cacheWriteTokens()))
                .add(priced(pricing.cacheReadPricePerMillion(), usage.cacheReadTokens()));
    }

    /** Batch API usage, at the model's prices less its batch discount. */
    public static BigDecimal batchCostUsd(ModelPricing pricing, long inputTokens, long outputTokens) {
        return costUsd(pricing, inputTokens, outputTokens)
                .multiply(BigDecimal.ONE.subtract(pricing.batchDiscount()), MathContext.DECIMAL64);
    }

    public static BigDecimal providerCacheSavingsUsd(ModelPricing pricing, Usage usage) {
        return priced(pricing.inputPricePerMillion().subtract(pricing.cacheReadPricePerMillion()), usage.cacheReadTokens());
    }

    private static BigDecimal priced(BigDecimal pricePerMillion, long tokens) {
        return pricePerMillion
                .multiply(BigDecimal.valueOf(tokens), MathContext.DECIMAL64)
                .divide(ONE_MILLION, MathContext.DECIMAL64);
    }
}
