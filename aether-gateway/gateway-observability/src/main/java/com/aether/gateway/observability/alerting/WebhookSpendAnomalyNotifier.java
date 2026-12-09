package com.aether.gateway.observability.alerting;

import com.aether.gateway.core.domain.anomaly.AnomalyAction;
import com.aether.gateway.core.domain.anomaly.SpendAnomaly;
import com.aether.gateway.core.port.SpendAnomalyNotifierPort;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/** Issue #116: posts a detected spend spike to the budget alert webhooks (generic JSON or Slack). */
public class WebhookSpendAnomalyNotifier implements SpendAnomalyNotifierPort {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final WebhookBudgetAlertNotifier channel;

    public WebhookSpendAnomalyNotifier(WebhookBudgetAlertNotifier channel) {
        this.channel = channel;
    }

    @Override
    public void deliver(SpendAnomaly anomaly) {
        channel.deliver(format -> JSON.writeValueAsString(format == WebhookTarget.Format.SLACK ? slack(anomaly) : generic(anomaly)),
                "spend anomaly for key " + anomaly.keyId());
    }

    private static Map<String, Object> generic(SpendAnomaly anomaly) {
        var body = new LinkedHashMap<String, Object>();
        body.put("event", "aether.spend.anomaly");
        body.put("key_id", anomaly.keyId());
        body.put("anomaly_action", anomaly.action().wireName());
        body.put("window_spend_usd", anomaly.windowSpendUsd());
        body.put("baseline_spend_usd", anomaly.baselineSpendUsd());
        body.put("multiplier", anomaly.multiplier());
        body.put("window_seconds", anomaly.window().toSeconds());
        body.put("detected_at", anomaly.detectedAt().toString());
        return body;
    }

    private static Map<String, Object> slack(SpendAnomaly anomaly) {
        String consequence = anomaly.action() == AnomalyAction.BLOCK
                ? " The key is paused until an operator unpauses it."
                : "";
        return Map.of("text", ":rotating_light: Aether spend anomaly: API key `%s` spent $%s in the last %d minutes (baseline $%s).%s".formatted(
                anomaly.keyId(), anomaly.windowSpendUsd().toPlainString(), anomaly.window().toMinutes(),
                anomaly.baselineSpendUsd().stripTrailingZeros().toPlainString(), consequence));
    }
}
