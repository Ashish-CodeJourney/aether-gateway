package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BudgetAlertPolicyTest {

    private static final BudgetAlertPolicy DEFAULT = new BudgetAlertPolicy(List.of(50, 80, 100), true);

    private static BudgetForecast forecast(long tokens, long projected, Long tokenBudget, String cost, String projectedCost, String usdBudget) {
        return new BudgetForecast("key-1", YearMonth.of(2026, 11), Instant.parse("2026-11-16T00:00:00Z"), 0.5,
                tokens, projected, tokenBudget,
                new BigDecimal(cost), new BigDecimal(projectedCost), usdBudget == null ? null : new BigDecimal(usdBudget));
    }

    private static List<String> ids(List<BudgetAlert> alerts) {
        return alerts.stream().map(BudgetAlert::id).toList();
    }

    @Test
    void firesNothingBelowTheLowestThresholdWhenTheForecastIsWithinBudget() {
        assertThat(DEFAULT.evaluate(forecast(4_999, 9_998, 10_000L, "0", "0", null))).isEmpty();
    }

    @Test
    void firesAThresholdExactlyWhenUsageReachesIt() {
        assertThat(ids(DEFAULT.evaluate(forecast(5_000, 9_000, 10_000L, "0", "0", null)))).containsExactly("usage-50");
    }

    @Test
    void firesEveryThresholdAlreadyCrossed() {
        assertThat(ids(DEFAULT.evaluate(forecast(8_000, 9_000, 10_000L, "0", "0", null)))).containsExactly("usage-50", "usage-80");
    }

    @Test
    void firesTheForecastAlertOnlyWhenTheProjectionExceedsTheBudget() {
        assertThat(ids(DEFAULT.evaluate(forecast(100, 10_000, 10_000L, "0", "0", null)))).isEmpty();
        assertThat(ids(DEFAULT.evaluate(forecast(100, 10_001, 10_000L, "0", "0", null)))).containsExactly("forecast-exceeds");
    }

    @Test
    void aUsdProjectionLandingExactlyOnBudgetDoesNotFireTheForecastAlert() {
        assertThat(ids(DEFAULT.evaluate(forecast(0, 0, null, "1", "20.00", "20")))).isEmpty();
    }

    @Test
    void theForecastAlertCanBeSwitchedOff() {
        var policy = new BudgetAlertPolicy(List.of(50), false);

        assertThat(ids(policy.evaluate(forecast(100, 20_000, 10_000L, "0", "0", null)))).isEmpty();
    }

    @Test
    void evaluatesTheUsdBudgetIndependentlyOfTheTokenBudget() {
        var alerts = DEFAULT.evaluate(forecast(0, 0, null, "10", "20.01", "20"));

        assertThat(ids(alerts)).containsExactly("usage-50", "forecast-exceeds");
    }

    @Test
    void aThresholdFiresWhenEitherBudgetCrossesIt() {
        assertThat(ids(DEFAULT.evaluate(forecast(1_000, 1_000, 10_000L, "16", "16", "20")))).containsExactly("usage-50", "usage-80");
    }

    @Test
    void firesNothingForAKeyWithNoBudget() {
        assertThat(DEFAULT.evaluate(forecast(1_000_000, 9_000_000, null, "999", "9999", null))).isEmpty();
    }

    @Test
    void alertsCarryTheForecastTheyWereRaisedFrom() {
        var source = forecast(10_000, 20_000, 10_000L, "0", "0", null);

        var alerts = DEFAULT.evaluate(source);

        assertThat(alerts).allSatisfy(a -> {
            assertThat(a.forecast()).isEqualTo(source);
            assertThat(a.keyId()).isEqualTo("key-1");
            assertThat(a.month()).isEqualTo(YearMonth.of(2026, 11));
        });
        assertThat(alerts).filteredOn(a -> a.id().equals("usage-100")).singleElement()
                .satisfies(a -> assertThat(a.thresholdPercent()).isEqualTo(100));
        assertThat(alerts).filteredOn(a -> a.id().equals("forecast-exceeds")).singleElement()
                .satisfies(a -> assertThat(a.kind()).isEqualTo(BudgetAlert.Kind.FORECAST_EXCEEDS_BUDGET));
    }

    @Test
    void thresholdsAreSortedAndMustBePositive() {
        assertThat(new BudgetAlertPolicy(List.of(80, 50), true).thresholdPercents()).containsExactly(50, 80);
        assertThatThrownBy(() -> new BudgetAlertPolicy(List.of(0), true)).isInstanceOf(IllegalArgumentException.class);
    }
}
