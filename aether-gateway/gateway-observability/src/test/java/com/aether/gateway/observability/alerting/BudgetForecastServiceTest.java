package com.aether.gateway.observability.alerting;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.BudgetAlert;
import com.aether.gateway.core.domain.BudgetAlertPolicy;
import com.aether.gateway.core.domain.CreatedApiKey;
import com.aether.gateway.core.domain.UsageAggregate;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.BudgetAlertDedupePort;
import com.aether.gateway.core.port.BudgetAlertNotifierPort;
import com.aether.gateway.core.port.UsageQueryPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

class BudgetForecastServiceTest {

    private static final Instant MID_NOVEMBER = Instant.parse("2026-11-16T00:00:00Z");
    private static final BudgetAlertPolicy POLICY = new BudgetAlertPolicy(List.of(50, 80, 100), true);

    private record Keys(List<ApiKeySummary> summaries) implements ApiKeyAdminPort {
        @Override
        public CreatedApiKey create(String name, List<String> tags, Integer rpsLimit, Integer concurrencyLimit, Long monthlyTokenBudget,
                                    Integer maxReasoningBudgetTokens) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<ApiKeySummary> list() {
            return summaries;
        }

        @Override
        public Optional<ApiKeySummary> update(String id, Boolean enabled, Integer rpsLimit, Integer concurrencyLimit, Long monthlyTokenBudget,
                                    Integer maxReasoningBudgetTokens) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean delete(String id) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class SetDedupe implements BudgetAlertDedupePort {
        private final Set<String> fired = ConcurrentHashMap.newKeySet();

        @Override
        public boolean markFired(String keyId, YearMonth month, String alertId) {
            return fired.add(keyId + month + alertId);
        }

        @Override
        public void release(String keyId, YearMonth month, String alertId) {
            fired.remove(keyId + month + alertId);
        }
    }

    private static ApiKeySummary key(String id, Long tokenBudget, String usdBudget, boolean enabled) {
        return new ApiKeySummary(id, id, "ak_", List.of(), null, null, tokenBudget,
                usdBudget == null ? null : new BigDecimal(usdBudget), enabled, MID_NOVEMBER.minusSeconds(86_400 * 30));
    }

    private static UsageAggregate usage(String keyId, long input, long output, String cost) {
        return new UsageAggregate(keyId, 10, input, output, new BigDecimal(cost), BigDecimal.ZERO);
    }

    private record Captured(List<Instant> from, List<Instant> to, List<String> groupBy) {
    }

    private static BudgetForecastService service(List<ApiKeySummary> keys, UsageQueryPort usage, BudgetAlertDedupePort dedupe, BudgetAlertNotifierPort notifier) {
        return new BudgetForecastService(new Keys(keys), usage, dedupe, notifier, POLICY, Clock.fixed(MID_NOVEMBER, ZoneOffset.UTC));
    }

    @Test
    void forecastsAKeyFromItsMonthToDateUsageAndBudgets() {
        var captured = new Captured(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        UsageQueryPort usage = (from, to, groupBy, apiKeyId) -> {
            captured.from().add(from);
            captured.to().add(to);
            captured.groupBy().add(groupBy);
            return List.of(usage("key-1", 600, 400, "2.5"), usage("key-2", 1, 1, "0"));
        };

        var forecast = service(List.of(key("key-1", 10_000L, "20", true)), usage, new SetDedupe(), BudgetAlertNotifierPort.NONE)
                .forecastFor("key-1").orElseThrow();

        assertThat(captured.from()).containsExactly(Instant.parse("2026-11-01T00:00:00Z"));
        assertThat(captured.to()).containsExactly(MID_NOVEMBER);
        assertThat(captured.groupBy()).containsExactly("key");
        assertThat(forecast.tokensToDate()).isEqualTo(1_000);
        assertThat(forecast.projectedTokens()).isEqualTo(2_000);
        assertThat(forecast.costToDateUsd()).isEqualByComparingTo("2.5");
        assertThat(forecast.tokenBudget()).isEqualTo(10_000L);
        assertThat(forecast.usdBudget()).isEqualByComparingTo("20");
    }

    @Test
    void aKeyWithNoTrafficThisMonthForecastsZero() {
        var forecast = service(List.of(key("key-1", 10_000L, null, true)), (f, t, g, k) -> List.of(), new SetDedupe(), BudgetAlertNotifierPort.NONE)
                .forecastFor("key-1").orElseThrow();

        assertThat(forecast.tokensToDate()).isZero();
        assertThat(forecast.projectedTokens()).isZero();
        assertThat(forecast.costToDateUsd()).isEqualByComparingTo("0");
    }

    @Test
    void anUnknownKeyHasNoForecast() {
        assertThat(service(List.of(), (f, t, g, k) -> List.of(), new SetDedupe(), BudgetAlertNotifierPort.NONE).forecastFor("nope")).isEmpty();
    }

    @Test
    void forecastsEveryEnabledKey() {
        var forecasts = service(List.of(key("a", null, null, true), key("b", null, null, false), key("c", null, null, true)),
                (f, t, g, k) -> List.of(), new SetDedupe(), BudgetAlertNotifierPort.NONE).forecastAll();

        assertThat(forecasts).extracting(f -> f.keyId()).containsExactly("a", "c");
    }

    @Test
    void deliversEachCrossedThresholdOncePerKeyPerMonth() {
        List<BudgetAlert> delivered = new ArrayList<>();
        var svc = service(List.of(key("key-1", 10_000L, null, true)), (f, t, g, k) -> List.of(usage("key-1", 8_000, 0, "0")),
                new SetDedupe(), alert -> delivered.add(alert));

        svc.evaluateAlerts();
        svc.evaluateAlerts();

        assertThat(delivered).extracting(BudgetAlert::id).containsExactly("usage-50", "usage-80", "forecast-exceeds");
    }

    @Test
    void aFailedDeliveryIsRetriedOnTheNextPass() {
        List<String> attempts = new ArrayList<>();
        var failFirstPass = new AtomicBoolean(true);
        var svc = service(List.of(key("key-1", 10_000L, null, true)), (f, t, g, k) -> List.of(usage("key-1", 5_000, 0, "0")),
                new SetDedupe(), alert -> {
                    attempts.add(alert.id());
                    return !failFirstPass.get();
                });

        svc.evaluateAlerts();
        failFirstPass.set(false);
        svc.evaluateAlerts();
        svc.evaluateAlerts();

        assertThat(attempts).containsExactly("usage-50", "usage-50");
    }

    @Test
    void disabledKeysAreNotAlerted() {
        List<BudgetAlert> delivered = new ArrayList<>();
        service(List.of(key("key-1", 10_000L, null, false)), (f, t, g, k) -> List.of(usage("key-1", 9_000, 0, "0")),
                new SetDedupe(), alert -> delivered.add(alert)).evaluateAlerts();

        assertThat(delivered).isEmpty();
    }

    @Test
    void failuresInTheAlertingPassAreContainedAndReported() {
        UsageQueryPort broken = (f, t, g, k) -> {
            throw new IllegalStateException("db down");
        };

        int delivered = service(List.of(key("key-1", 10_000L, null, true)), broken, new SetDedupe(), BudgetAlertNotifierPort.NONE).evaluateAlerts();

        assertThat(delivered).isZero();
    }

    @Test
    void aNotifierThatThrowsReleasesTheAlertAndDoesNotStopOtherKeys() {
        List<String> delivered = new ArrayList<>();
        var dedupe = new SetDedupe();
        var svc = service(List.of(key("bad", 10_000L, null, true), key("good", 10_000L, null, true)),
                (f, t, g, k) -> List.of(usage("bad", 5_000, 0, "0"), usage("good", 5_000, 0, "0")),
                dedupe, alert -> {
                    if (alert.keyId().equals("bad")) {
                        throw new IllegalStateException("boom");
                    }
                    return delivered.add(alert.keyId());
                });

        int count = svc.evaluateAlerts();

        assertThat(count).isEqualTo(1);
        assertThat(delivered).containsExactly("good");
        assertThat(dedupe.markFired("bad", YearMonth.of(2026, 11), "usage-50")).isTrue();
    }
}
