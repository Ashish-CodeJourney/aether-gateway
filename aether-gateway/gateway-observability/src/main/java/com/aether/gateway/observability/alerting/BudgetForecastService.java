package com.aether.gateway.observability.alerting;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.BudgetAlert;
import com.aether.gateway.core.domain.BudgetAlertPolicy;
import com.aether.gateway.core.domain.BudgetForecast;
import com.aether.gateway.core.domain.BudgetForecaster;
import com.aether.gateway.core.domain.MonthToDateUsage;
import com.aether.gateway.core.domain.UsageAggregate;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.BudgetAlertDedupePort;
import com.aether.gateway.core.port.BudgetAlertNotifierPort;
import com.aether.gateway.core.port.BudgetForecastUseCase;
import com.aether.gateway.core.port.UsageQueryPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

public class BudgetForecastService implements BudgetForecastUseCase {

    private static final Logger log = LoggerFactory.getLogger(BudgetForecastService.class);

    private final ApiKeyAdminPort apiKeys;
    private final UsageQueryPort usageQuery;
    private final BudgetAlertDedupePort dedupe;
    private final BudgetAlertNotifierPort notifier;
    private final BudgetAlertPolicy policy;
    private final Clock clock;

    public BudgetForecastService(
            ApiKeyAdminPort apiKeys, UsageQueryPort usageQuery, BudgetAlertDedupePort dedupe,
            BudgetAlertNotifierPort notifier, BudgetAlertPolicy policy, Clock clock) {
        this.apiKeys = apiKeys;
        this.usageQuery = usageQuery;
        this.dedupe = dedupe;
        this.notifier = notifier;
        this.policy = policy;
        this.clock = clock;
    }

    @Override
    public Optional<BudgetForecast> forecastFor(String keyId) {
        Instant now = clock.instant();
        return apiKeys.list().stream()
                .filter(key -> key.id().equals(keyId))
                .findFirst()
                .map(key -> forecast(key, monthToDate(now), now));
    }

    @Override
    public List<BudgetForecast> forecastAll() {
        Instant now = clock.instant();
        Map<String, MonthToDateUsage> usage = monthToDate(now);
        return apiKeys.list().stream()
                .filter(ApiKeySummary::enabled)
                .map(key -> forecast(key, usage, now))
                .toList();
    }

    public int evaluateAlerts() {
        try {
            return forecastAll().stream()
                    .flatMap(forecast -> policy.evaluate(forecast).stream())
                    .filter(alert -> dedupe.markFired(alert.keyId(), alert.month(), alert.id()))
                    .mapToInt(alert -> deliver(alert) ? 1 : 0)
                    .sum();
        } catch (RuntimeException e) {
            log.error("budget alert evaluation pass failed; will retry on the next pass", e);
            return 0;
        }
    }

    private boolean deliver(BudgetAlert alert) {
        boolean delivered = safeDeliver(alert);
        if (!delivered) {
            dedupe.release(alert.keyId(), alert.month(), alert.id());
        }
        return delivered;
    }

    private boolean safeDeliver(BudgetAlert alert) {
        try {
            return notifier.deliver(alert);
        } catch (RuntimeException e) {
            log.warn("budget alert {} for key {} failed to deliver", alert.id(), alert.keyId(), e);
            return false;
        }
    }

    private static BudgetForecast forecast(ApiKeySummary key, Map<String, MonthToDateUsage> usage, Instant now) {
        return BudgetForecaster.forecast(
                usage.getOrDefault(key.id(), MonthToDateUsage.none(key.id())),
                key.monthlyTokenBudget(), key.monthlyUsdBudget(), now);
    }

    private Map<String, MonthToDateUsage> monthToDate(Instant now) {
        Instant monthStart = BudgetForecaster.monthStart(BudgetForecaster.monthOf(now));
        return usageQuery.query(monthStart, now, "key").stream()
                .map(BudgetForecastService::toUsage)
                .collect(Collectors.toUnmodifiableMap(MonthToDateUsage::keyId, Function.identity(), (a, b) -> a));
    }

    private static MonthToDateUsage toUsage(UsageAggregate row) {
        return new MonthToDateUsage(row.groupValue(), row.inputTokens() + row.outputTokens(), row.costUsd());
    }
}
