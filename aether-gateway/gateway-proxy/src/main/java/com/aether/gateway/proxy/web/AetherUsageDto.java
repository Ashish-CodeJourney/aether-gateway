package com.aether.gateway.proxy.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonRawValue;

import java.math.BigDecimal;

/** A stream's final {@code aether} object; {@code receipt} is the signed receipt JSON (issue #108), present only when receipts are on. */
public record AetherUsageDto(
        BigDecimal costUsd,
        @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal sessionCostUsd,
        int providerCacheReadTokens,
        int providerCacheWriteTokens,
        @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal tierSavingsUsd,
        @JsonInclude(JsonInclude.Include.NON_NULL) @JsonRawValue String receipt) {

    public AetherUsageDto(BigDecimal costUsd, BigDecimal sessionCostUsd, int providerCacheReadTokens, int providerCacheWriteTokens,
            BigDecimal tierSavingsUsd) {
        this(costUsd, sessionCostUsd, providerCacheReadTokens, providerCacheWriteTokens, tierSavingsUsd, null);
    }

    public AetherUsageDto(BigDecimal costUsd, BigDecimal sessionCostUsd, int providerCacheReadTokens, int providerCacheWriteTokens) {
        this(costUsd, sessionCostUsd, providerCacheReadTokens, providerCacheWriteTokens, null, null);
    }

    public AetherUsageDto withReceipt(String signedReceiptJson) {
        return new AetherUsageDto(costUsd, sessionCostUsd, providerCacheReadTokens, providerCacheWriteTokens, tierSavingsUsd, signedReceiptJson);
    }
}
