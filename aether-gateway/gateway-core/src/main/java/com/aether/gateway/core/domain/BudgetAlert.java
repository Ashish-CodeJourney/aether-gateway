package com.aether.gateway.core.domain;

import java.time.YearMonth;

public record BudgetAlert(Kind kind, Integer thresholdPercent, BudgetForecast forecast) {

    public enum Kind {
        USAGE_THRESHOLD,
        FORECAST_EXCEEDS_BUDGET
    }

    public static BudgetAlert usageThreshold(int percent, BudgetForecast forecast) {
        return new BudgetAlert(Kind.USAGE_THRESHOLD, percent, forecast);
    }

    public static BudgetAlert forecastExceeds(BudgetForecast forecast) {
        return new BudgetAlert(Kind.FORECAST_EXCEEDS_BUDGET, null, forecast);
    }

    public String id() {
        return kind == Kind.USAGE_THRESHOLD ? "usage-" + thresholdPercent : "forecast-exceeds";
    }

    public String keyId() {
        return forecast.keyId();
    }

    public YearMonth month() {
        return forecast.month();
    }
}
