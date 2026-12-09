package com.aether.gateway.proxy.web;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

public record AetherUsageDto(
        BigDecimal costUsd,
        @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal sessionCostUsd,
        int providerCacheReadTokens,
        int providerCacheWriteTokens,
        @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal tierSavingsUsd) {
}
