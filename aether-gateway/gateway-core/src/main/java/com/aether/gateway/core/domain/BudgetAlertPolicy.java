package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Stream;

public record BudgetAlertPolicy(List<Integer> thresholdPercents, boolean forecastAlertEnabled) {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    public BudgetAlertPolicy {
        if (thresholdPercents.stream().anyMatch(p -> p <= 0)) {
            throw new IllegalArgumentException("alert threshold percentages must be positive: " + thresholdPercents);
        }
        thresholdPercents = thresholdPercents.stream().sorted().distinct().toList();
    }

    public List<BudgetAlert> evaluate(BudgetForecast forecast) {
        Stream<BudgetAlert> usage = thresholdPercents.stream()
                .filter(percent -> reached(forecast, percent))
                .map(percent -> BudgetAlert.usageThreshold(percent, forecast));
        Stream<BudgetAlert> projected = forecastAlertEnabled && projectionExceedsBudget(forecast)
                ? Stream.of(BudgetAlert.forecastExceeds(forecast))
                : Stream.empty();
        return Stream.concat(usage, projected).toList();
    }

    private static boolean reached(BudgetForecast f, int percent) {
        boolean tokens = f.hasTokenBudget() && f.tokensToDate() * 100 >= (long) percent * f.tokenBudget();
        boolean usd = f.hasUsdBudget() && f.costToDateUsd().multiply(HUNDRED).compareTo(f.usdBudget().multiply(BigDecimal.valueOf(percent))) >= 0;
        return tokens || usd;
    }

    private static boolean projectionExceedsBudget(BudgetForecast f) {
        boolean tokens = f.hasTokenBudget() && f.projectedTokens() > f.tokenBudget();
        boolean usd = f.hasUsdBudget() && f.projectedCostUsd().compareTo(f.usdBudget()) > 0;
        return tokens || usd;
    }
}
