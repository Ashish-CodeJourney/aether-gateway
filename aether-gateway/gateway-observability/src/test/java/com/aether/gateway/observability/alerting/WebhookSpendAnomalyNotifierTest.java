package com.aether.gateway.observability.alerting;

import com.aether.gateway.core.domain.anomaly.AnomalyAction;
import com.aether.gateway.core.domain.anomaly.SpendAnomaly;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WebhookSpendAnomalyNotifierTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final URI GENERIC_URL = URI.create("https://hooks.example.com/aether");
    private static final URI SLACK_URL = URI.create("https://hooks.slack.com/services/T/B/X");

    private record Call(URI url, String body) {
    }

    private static SpendAnomaly anomaly() {
        return new SpendAnomaly("6a2f4c1e-0000-4000-8000-000000000116", AnomalyAction.BLOCK, new BigDecimal("12.50"),
                new BigDecimal("0.40"), new BigDecimal("5"), Duration.ofMinutes(5), Instant.parse("2026-12-01T10:00:00Z"));
    }

    private static List<Call> deliver(List<WebhookTarget> targets) {
        List<Call> calls = new ArrayList<>();
        WebhookTransport transport = (url, json) -> {
            calls.add(new Call(url, json));
            return 200;
        };
        var channel = new WebhookBudgetAlertNotifier(targets, transport, url -> {
        }, 1, Duration.ZERO, d -> {
        });
        new WebhookSpendAnomalyNotifier(channel).deliver(anomaly());
        return calls;
    }

    @Test
    void aGenericWebhookReceivesTheSpikeFigures() {
        List<Call> calls = deliver(List.of(new WebhookTarget(GENERIC_URL, WebhookTarget.Format.GENERIC)));

        JsonNode body = JSON.readTree(calls.getFirst().body());
        assertThat(body.get("event").asText()).isEqualTo("aether.spend.anomaly");
        assertThat(body.get("key_id").asText()).isEqualTo("6a2f4c1e-0000-4000-8000-000000000116");
        assertThat(body.get("anomaly_action").asText()).isEqualTo("block");
        assertThat(body.get("window_spend_usd").decimalValue()).isEqualByComparingTo("12.50");
        assertThat(body.get("baseline_spend_usd").decimalValue()).isEqualByComparingTo("0.40");
        assertThat(body.get("window_seconds").asLong()).isEqualTo(300);
        assertThat(body.get("detected_at").asText()).isEqualTo("2026-12-01T10:00:00Z");
    }

    @Test
    void aSlackWebhookReceivesAReadableMessageThatSaysTheKeyIsPaused() {
        List<Call> calls = deliver(List.of(new WebhookTarget(SLACK_URL, WebhookTarget.Format.SLACK)));

        String text = JSON.readTree(calls.getFirst().body()).get("text").asText();
        assertThat(text).contains("6a2f4c1e-0000-4000-8000-000000000116").contains("$12.50").contains("paused");
    }
}
