package com.aether.gateway.observability.alerting;

import com.aether.gateway.core.domain.BudgetAlert;
import com.aether.gateway.core.domain.BudgetForecast;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

final class BudgetAlertPayloads {

    private static final ObjectMapper JSON = new ObjectMapper();

    private BudgetAlertPayloads() {
    }

    static String render(BudgetAlert alert, WebhookTarget.Format format) {
        return JSON.writeValueAsString(format == WebhookTarget.Format.SLACK ? slack(alert) : generic(alert));
    }

    private static Map<String, Object> generic(BudgetAlert alert) {
        BudgetForecast f = alert.forecast();
        var body = new LinkedHashMap<String, Object>();
        body.put("event", "aether.budget.alert");
        body.put("alert", alert.id());
        body.put("kind", alert.kind().name());
        body.put("threshold_percent", alert.thresholdPercent());
        body.put("key_id", f.keyId());
        body.put("month", f.month().toString());
        body.put("as_of", f.asOf().toString());
        body.put("tokens_to_date", f.tokensToDate());
        body.put("projected_tokens", f.projectedTokens());
        body.put("token_budget", f.tokenBudget());
        body.put("cost_to_date_usd", f.costToDateUsd());
        body.put("projected_cost_usd", f.projectedCostUsd());
        body.put("usd_budget", f.usdBudget());
        return body;
    }

    private static Map<String, Object> slack(BudgetAlert alert) {
        return Map.of("text", headline(alert) + " " + figures(alert.forecast()));
    }

    private static String headline(BudgetAlert alert) {
        return alert.kind() == BudgetAlert.Kind.USAGE_THRESHOLD
                ? ":warning: Aether budget alert: API key `%s` has used %d%% of its %s budget.".formatted(alert.keyId(), alert.thresholdPercent(), alert.month())
                : ":chart_with_upwards_trend: Aether budget forecast: API key `%s` is projected to exceed its %s budget.".formatted(alert.keyId(), alert.month());
    }

    private static String figures(BudgetForecast f) {
        return "Tokens %d (projected %d, budget %s). Spend $%s (projected $%s, budget %s).".formatted(
                f.tokensToDate(), f.projectedTokens(), f.tokenBudget() == null ? "none" : f.tokenBudget(),
                f.costToDateUsd().toPlainString(), f.projectedCostUsd().toPlainString(),
                f.usdBudget() == null ? "none" : "$" + f.usdBudget().toPlainString());
    }
}
