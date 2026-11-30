package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class BudgetForecasterTest {

    private static final Instant TENTH_OF_A_30_DAY_MONTH = Instant.parse("2026-11-04T00:00:00Z");
    private static final Instant HALF_WAY_THROUGH_NOVEMBER = Instant.parse("2026-11-16T00:00:00Z");

    private static MonthToDateUsage usage(long tokens, String cost) {
        return new MonthToDateUsage("key-1", tokens, new BigDecimal(cost));
    }

    @Test
    void projectsMonthEndUsageLinearlyFromTheMonthToDateRate() {
        var forecast = BudgetForecaster.forecast(usage(1_000, "2.50"), 10_000L, new BigDecimal("20"), HALF_WAY_THROUGH_NOVEMBER);

        assertThat(forecast.month()).isEqualTo(YearMonth.of(2026, 11));
        assertThat(forecast.elapsedFraction()).isEqualTo(0.5);
        assertThat(forecast.tokensToDate()).isEqualTo(1_000);
        assertThat(forecast.projectedTokens()).isEqualTo(2_000);
        assertThat(forecast.costToDateUsd()).isEqualByComparingTo("2.50");
        assertThat(forecast.projectedCostUsd()).isEqualByComparingTo("5.00");
        assertThat(forecast.tokenBudget()).isEqualTo(10_000L);
        assertThat(forecast.usdBudget()).isEqualByComparingTo("20");
    }

    @Test
    void scalesByTheExactFractionOfTheMonthElapsed() {
        var forecast = BudgetForecaster.forecast(usage(300, "0.30"), null, null, TENTH_OF_A_30_DAY_MONTH);

        assertThat(forecast.elapsedFraction()).isEqualTo(0.1);
        assertThat(forecast.projectedTokens()).isEqualTo(3_000);
        assertThat(forecast.projectedCostUsd()).isEqualByComparingTo("3.00");
    }

    @Test
    void roundsProjectedTokensHalfUpToAWholeToken() {
        var forecast = BudgetForecaster.forecast(usage(1, "0"), null, null, Instant.parse("2026-11-13T00:00:00Z"));

        assertThat(forecast.elapsedFraction()).isEqualTo(0.4);
        assertThat(forecast.projectedTokens()).isEqualTo(3);
    }

    @Test
    void usesTheRealLengthOfTheMonth() {
        var forecast = BudgetForecaster.forecast(usage(14, "0"), null, null, Instant.parse("2026-02-15T00:00:00Z"));

        assertThat(forecast.elapsedFraction()).isEqualTo(0.5);
        assertThat(forecast.projectedTokens()).isEqualTo(28);
    }

    @Test
    void atTheVeryStartOfTheMonthProjectsNothingBeyondWhatIsAlreadyUsed() {
        var forecast = BudgetForecaster.forecast(usage(50, "1"), null, null, Instant.parse("2026-11-01T00:00:00Z"));

        assertThat(forecast.elapsedFraction()).isZero();
        assertThat(forecast.projectedTokens()).isEqualTo(50);
        assertThat(forecast.projectedCostUsd()).isEqualByComparingTo("1");
    }

    @Test
    void reportsUtilisationAgainstWhicheverBudgetsAreConfigured() {
        var forecast = BudgetForecaster.forecast(usage(2_500, "15"), 10_000L, new BigDecimal("20"), HALF_WAY_THROUGH_NOVEMBER);

        assertThat(forecast.tokenUtilization()).isEqualTo(0.25);
        assertThat(forecast.projectedTokenUtilization()).isEqualTo(0.5);
        assertThat(forecast.usdUtilization()).isEqualTo(0.75);
        assertThat(forecast.projectedUsdUtilization()).isEqualTo(1.5);
    }

    @Test
    void utilisationIsAbsentWhenNoBudgetIsConfigured() {
        var forecast = BudgetForecaster.forecast(usage(2_500, "15"), null, null, HALF_WAY_THROUGH_NOVEMBER);

        assertThat(forecast.tokenUtilization()).isNull();
        assertThat(forecast.projectedTokenUtilization()).isNull();
        assertThat(forecast.usdUtilization()).isNull();
        assertThat(forecast.projectedUsdUtilization()).isNull();
    }

    @Test
    void aZeroBudgetIsTreatedAsUnconfigured() {
        var forecast = BudgetForecaster.forecast(usage(1, "1"), 0L, BigDecimal.ZERO, HALF_WAY_THROUGH_NOVEMBER);

        assertThat(forecast.tokenUtilization()).isNull();
        assertThat(forecast.usdUtilization()).isNull();
    }
}
