package com.aether.gateway.observability.alerting;

import com.aether.gateway.core.domain.BudgetAlert;
import com.aether.gateway.core.domain.BudgetForecast;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookBudgetAlertNotifierTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final URI GENERIC_URL = URI.create("https://hooks.example.com/aether");
    private static final URI SLACK_URL = URI.create("https://hooks.slack.com/services/T/B/X");

    private record Call(URI url, String body) {
    }

    private static final class ScriptedTransport implements WebhookTransport {
        private final Deque<Object> script;
        private final List<Call> calls = new ArrayList<>();

        ScriptedTransport(Object... outcomes) {
            this.script = new ArrayDeque<>(List.of(outcomes));
        }

        @Override
        public int post(URI url, String json) throws IOException {
            calls.add(new Call(url, json));
            Object next = script.isEmpty() ? 200 : script.poll();
            if (next instanceof IOException e) {
                throw e;
            }
            return (Integer) next;
        }
    }

    private static final class RecordingSleeper implements WebhookBudgetAlertNotifier.Sleeper {
        private final List<Duration> sleeps = new ArrayList<>();

        @Override
        public void sleep(Duration duration) {
            sleeps.add(duration);
        }
    }

    private static BudgetAlert alert() {
        var forecast = new BudgetForecast("key-1", YearMonth.of(2026, 11), Instant.parse("2026-11-16T00:00:00Z"), 0.5,
                8_000, 16_000, 10_000L, new BigDecimal("4.00"), new BigDecimal("8.00"), new BigDecimal("10"));
        return BudgetAlert.usageThreshold(80, forecast);
    }

    private static WebhookBudgetAlertNotifier notifier(List<WebhookTarget> targets, WebhookTransport transport, RecordingSleeper sleeper) {
        return new WebhookBudgetAlertNotifier(targets, transport, url -> { }, 3, Duration.ofMillis(100), sleeper);
    }

    @Test
    void postsAGenericJsonPayloadDescribingTheAlert() throws Exception {
        var transport = new ScriptedTransport();

        boolean delivered = notifier(List.of(new WebhookTarget(GENERIC_URL, WebhookTarget.Format.GENERIC)), transport, new RecordingSleeper())
                .deliver(alert());

        assertThat(delivered).isTrue();
        assertThat(transport.calls).singleElement().satisfies(call -> assertThat(call.url()).isEqualTo(GENERIC_URL));
        JsonNode body = JSON.readTree(transport.calls.getFirst().body());
        assertThat(body.get("event").asString()).isEqualTo("aether.budget.alert");
        assertThat(body.get("alert").asString()).isEqualTo("usage-80");
        assertThat(body.get("kind").asString()).isEqualTo("USAGE_THRESHOLD");
        assertThat(body.get("threshold_percent").asInt()).isEqualTo(80);
        assertThat(body.get("key_id").asString()).isEqualTo("key-1");
        assertThat(body.get("month").asString()).isEqualTo("2026-11");
        assertThat(body.get("tokens_to_date").asLong()).isEqualTo(8_000);
        assertThat(body.get("projected_tokens").asLong()).isEqualTo(16_000);
        assertThat(body.get("token_budget").asLong()).isEqualTo(10_000);
        assertThat(body.get("cost_to_date_usd").decimalValue()).isEqualByComparingTo("4.00");
        assertThat(body.get("projected_cost_usd").decimalValue()).isEqualByComparingTo("8.00");
        assertThat(body.get("usd_budget").decimalValue()).isEqualByComparingTo("10");
    }

    @Test
    void postsASlackCompatibleTextPayloadToSlackTargets() throws Exception {
        var transport = new ScriptedTransport();

        notifier(List.of(new WebhookTarget(SLACK_URL, WebhookTarget.Format.SLACK)), transport, new RecordingSleeper()).deliver(alert());

        JsonNode body = JSON.readTree(transport.calls.getFirst().body());
        assertThat(body.get("text").asString()).contains("key-1").contains("80%").contains("2026-11").contains("16000");
    }

    @Test
    void deliversToEveryConfiguredTarget() {
        var transport = new ScriptedTransport();

        notifier(List.of(new WebhookTarget(GENERIC_URL, WebhookTarget.Format.GENERIC), new WebhookTarget(SLACK_URL, WebhookTarget.Format.SLACK)),
                transport, new RecordingSleeper()).deliver(alert());

        assertThat(transport.calls).extracting(Call::url).containsExactly(GENERIC_URL, SLACK_URL);
    }

    @Test
    void retriesFailedDeliveriesWithExponentialBackoff() {
        var transport = new ScriptedTransport(500, new IOException("reset"), 204);
        var sleeper = new RecordingSleeper();

        boolean delivered = notifier(List.of(new WebhookTarget(GENERIC_URL, WebhookTarget.Format.GENERIC)), transport, sleeper).deliver(alert());

        assertThat(delivered).isTrue();
        assertThat(transport.calls).hasSize(3);
        assertThat(sleeper.sleeps).containsExactly(Duration.ofMillis(100), Duration.ofMillis(200));
    }

    @Test
    void doublesTheBackoffOnEveryRetry() {
        var transport = new ScriptedTransport(500, 500, 500, 500);
        var sleeper = new RecordingSleeper();

        new WebhookBudgetAlertNotifier(List.of(new WebhookTarget(GENERIC_URL, WebhookTarget.Format.GENERIC)), transport, url -> { },
                4, Duration.ofMillis(100), sleeper).deliver(alert());

        assertThat(sleeper.sleeps).containsExactly(Duration.ofMillis(100), Duration.ofMillis(200), Duration.ofMillis(400));
    }

    @Test
    void givesUpAfterTheMaximumAttemptsAndReportsFailureWithoutThrowing() {
        var transport = new ScriptedTransport(500, 502, 503, 200);
        var sleeper = new RecordingSleeper();

        boolean delivered = notifier(List.of(new WebhookTarget(GENERIC_URL, WebhookTarget.Format.GENERIC)), transport, sleeper).deliver(alert());

        assertThat(delivered).isFalse();
        assertThat(transport.calls).hasSize(3);
        assertThat(sleeper.sleeps).hasSize(2);
    }

    @Test
    void treatsOnly2xxResponsesAsDelivered() {
        var transport = new ScriptedTransport(199, 300, 299);

        boolean delivered = notifier(List.of(new WebhookTarget(GENERIC_URL, WebhookTarget.Format.GENERIC)), transport, new RecordingSleeper()).deliver(alert());

        assertThat(delivered).isTrue();
        assertThat(transport.calls).hasSize(3);
    }

    @Test
    void oneFailingTargetDoesNotStopDeliveryToTheOthers() {
        var transport = new ScriptedTransport(500, 500, 500, 200);

        boolean delivered = notifier(List.of(new WebhookTarget(GENERIC_URL, WebhookTarget.Format.GENERIC), new WebhookTarget(SLACK_URL, WebhookTarget.Format.SLACK)),
                transport, new RecordingSleeper()).deliver(alert());

        assertThat(delivered).isFalse();
        assertThat(transport.calls).extracting(Call::url).last().isEqualTo(SLACK_URL);
    }

    @Test
    void rejectsTargetsTheSsrfCheckRefusesAtConstruction() {
        var targets = List.of(new WebhookTarget(URI.create("http://169.254.169.254/latest"), WebhookTarget.Format.GENERIC));

        assertThatThrownBy(() -> new WebhookBudgetAlertNotifier(targets, new ScriptedTransport(),
                url -> { throw new IllegalArgumentException("private address: " + url); }, 3, Duration.ofMillis(1), new RecordingSleeper()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("169.254.169.254");
    }
}
