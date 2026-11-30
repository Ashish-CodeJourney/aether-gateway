package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.YearMonth;

public record BudgetForecast(
        String keyId,
        YearMonth month,
        Instant asOf,
        double elapsedFraction,
        long tokensToDate,
        long projectedTokens,
        Long tokenBudget,
        BigDecimal costToDateUsd,
        BigDecimal projectedCostUsd,
        BigDecimal usdBudget) {

    public Double tokenUtilization() {
        return ratio(tokensToDate, tokenBudget);
    }

    public Double projectedTokenUtilization() {
        return ratio(projectedTokens, tokenBudget);
    }

    public Double usdUtilization() {
        return ratio(costToDateUsd, usdBudget);
    }

    public Double projectedUsdUtilization() {
        return ratio(projectedCostUsd, usdBudget);
    }

    public boolean projectedToExceedBudget() {
        boolean tokens = hasTokenBudget() && projectedTokens > tokenBudget;
        boolean usd = hasUsdBudget() && projectedCostUsd.compareTo(usdBudget) > 0;
        return tokens || usd;
    }

    public boolean hasTokenBudget() {
        return tokenBudget != null && tokenBudget > 0;
    }

    public boolean hasUsdBudget() {
        return usdBudget != null && usdBudget.signum() > 0;
    }

    private Double ratio(long used, Long budget) {
        return hasTokenBudget() ? (double) used / budget : null;
    }

    private Double ratio(BigDecimal used, BigDecimal budget) {
        return hasUsdBudget() ? used.divide(budget, 6, RoundingMode.HALF_UP).doubleValue() : null;
    }
}
