package com.aether.gateway.core.domain;

import java.math.BigDecimal;

/**
 * F6.3: price per 1,000,000 tokens for a (provider, model) pair, from the
 * configurable cost model. A cache price left unset falls back to the
 * input price, so a model with no prompt cache prices every input token
 * the same way it always has. {@code batchDiscount} is the fraction taken
 * off both prices for batch API usage (issue #26); unset, it is 0.5, the
 * half price every provider with a batch API charges today.
 */
public record ModelPricing(
        String provider,
        String model,
        BigDecimal inputPricePerMillion,
        BigDecimal outputPricePerMillion,
        BigDecimal cacheWritePricePerMillion,
        BigDecimal cacheReadPricePerMillion,
        BigDecimal batchDiscount) {

    public static final BigDecimal DEFAULT_BATCH_DISCOUNT = new BigDecimal("0.5");

    public ModelPricing {
        batchDiscount = batchDiscount == null ? DEFAULT_BATCH_DISCOUNT : batchDiscount;
        cacheWritePricePerMillion = cacheWritePricePerMillion == null ? inputPricePerMillion : cacheWritePricePerMillion;
        cacheReadPricePerMillion = cacheReadPricePerMillion == null ? inputPricePerMillion : cacheReadPricePerMillion;
    }

    public ModelPricing(String provider, String model, BigDecimal inputPricePerMillion, BigDecimal outputPricePerMillion,
                        BigDecimal cacheWritePricePerMillion, BigDecimal cacheReadPricePerMillion) {
        this(provider, model, inputPricePerMillion, outputPricePerMillion, cacheWritePricePerMillion, cacheReadPricePerMillion, null);
    }

    public ModelPricing withBatchDiscount(BigDecimal discount) {
        return new ModelPricing(provider, model, inputPricePerMillion, outputPricePerMillion,
                cacheWritePricePerMillion, cacheReadPricePerMillion, discount);
    }

    public ModelPricing(String provider, String model, BigDecimal inputPricePerMillion, BigDecimal outputPricePerMillion) {
        this(provider, model, inputPricePerMillion, outputPricePerMillion, null, null);
    }
}
