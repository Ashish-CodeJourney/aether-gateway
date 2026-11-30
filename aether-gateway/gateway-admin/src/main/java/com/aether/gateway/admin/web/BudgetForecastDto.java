package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.BudgetForecast;
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

import java.math.BigDecimal;

@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record BudgetForecastDto(
        String keyId,
        String month,
        String asOf,
        double elapsedFraction,
        long tokensToDate,
        long projectedTokens,
        Long tokenBudget,
        Double tokenUtilization,
        Double projectedTokenUtilization,
        BigDecimal costToDateUsd,
        BigDecimal projectedCostUsd,
        BigDecimal usdBudget,
        Double usdUtilization,
        Double projectedUsdUtilization,
        boolean projectedToExceedBudget) {

    static BudgetForecastDto from(BudgetForecast f) {
        return new BudgetForecastDto(
                f.keyId(), f.month().toString(), f.asOf().toString(), f.elapsedFraction(),
                f.tokensToDate(), f.projectedTokens(), f.tokenBudget(), f.tokenUtilization(), f.projectedTokenUtilization(),
                f.costToDateUsd(), f.projectedCostUsd(), f.usdBudget(), f.usdUtilization(), f.projectedUsdUtilization(),
                f.projectedToExceedBudget());
    }
}
