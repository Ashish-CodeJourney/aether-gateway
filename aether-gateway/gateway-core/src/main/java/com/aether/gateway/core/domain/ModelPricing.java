package com.aether.gateway.core.domain;

import java.math.BigDecimal;

/**
 * F6.3: price per 1,000,000 tokens for a (provider, model) pair, from the
 * configurable cost model. A cache price left unset falls back to the
 * input price, so a model with no prompt cache prices every input token
 * the same way it always has.
 */
public record ModelPricing(
        String provider,
        String model,
        BigDecimal inputPricePerMillion,
        BigDecimal outputPricePerMillion,
        BigDecimal cacheWritePricePerMillion,
        BigDecimal cacheReadPricePerMillion) {

    public ModelPricing {
        cacheWritePricePerMillion = cacheWritePricePerMillion == null ? inputPricePerMillion : cacheWritePricePerMillion;
        cacheReadPricePerMillion = cacheReadPricePerMillion == null ? inputPricePerMillion : cacheReadPricePerMillion;
    }

    public ModelPricing(String provider, String model, BigDecimal inputPricePerMillion, BigDecimal outputPricePerMillion) {
        this(provider, model, inputPricePerMillion, outputPricePerMillion, null, null);
    }
}
