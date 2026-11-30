package com.aether.gateway.core.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;

public final class BudgetForecaster {

    private static final int USD_SCALE = 6;

    private BudgetForecaster() {
    }

    public static BudgetForecast forecast(MonthToDateUsage usage, Long tokenBudget, BigDecimal usdBudget, Instant now) {
        YearMonth month = monthOf(now);
        long elapsed = Duration.between(monthStart(month), now).toSeconds();
        long total = Duration.between(monthStart(month), monthStart(month.plusMonths(1))).toSeconds();
        return new BudgetForecast(
                usage.keyId(), month, now, (double) elapsed / total,
                usage.tokens(), project(BigDecimal.valueOf(usage.tokens()), elapsed, total).setScale(0, RoundingMode.HALF_UP).longValueExact(),
                tokenBudget, usage.costUsd(), project(usage.costUsd(), elapsed, total), usdBudget);
    }

    public static YearMonth monthOf(Instant instant) {
        return YearMonth.from(instant.atOffset(ZoneOffset.UTC));
    }

    public static Instant monthStart(YearMonth month) {
        return month.atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    private static BigDecimal project(BigDecimal toDate, long elapsedSeconds, long totalSeconds) {
        if (elapsedSeconds <= 0) {
            return toDate;
        }
        return toDate.multiply(BigDecimal.valueOf(totalSeconds)).divide(BigDecimal.valueOf(elapsedSeconds), USD_SCALE, RoundingMode.HALF_UP);
    }
}
