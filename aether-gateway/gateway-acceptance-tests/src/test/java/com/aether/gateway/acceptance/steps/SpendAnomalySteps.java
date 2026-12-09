package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class SpendAnomalySteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayClient client = new GatewayClient();
    private AcceptanceEnvironment.CreatedKey key;
    private HttpResponse<String> response;

    @Given("an API key watched for spend anomalies with action {string} and a floor of {double} USD")
    public void anApiKeyWatchedForSpendAnomalies(String action, double floor) {
        key = AcceptanceEnvironment.createApiKeyWithId(null, null, null);
        String body = JSON.writeValueAsString(Map.of("anomaly_action", action, "multiplier", 3, "min_spend_usd", floor));
        HttpResponse<String> stored = AcceptanceEnvironment.adminPut("/admin/api-keys/" + key.id() + "/spend-anomaly", body);
        assertThat(stored.statusCode()).as(stored.body()).isEqualTo(200);
    }

    @When("the key sends {int} chat completion(s)")
    public void theKeySendsChatCompletions(int count) throws Exception {
        String body = JSON.writeValueAsString(Map.of("model", "mock", "messages", List.of(Map.of("role", "user", "content", "hello"))));
        for (int i = 0; i < count; i++) {
            response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                    body, key.rawKey(), Map.of("X-Aether-No-Cache", "true"));
        }
    }

    @When("an operator unpauses the key")
    public void anOperatorUnpausesTheKey() {
        HttpResponse<String> unpaused = AcceptanceEnvironment.adminPost("/admin/api-keys/" + key.id() + "/spend-anomaly/unpause", "");
        assertThat(unpaused.statusCode()).as(unpaused.body()).isEqualTo(200);
        assertThat(JSON.readTree(unpaused.body()).get("paused").asBoolean()).isFalse();
    }

    @Then("the key's spend anomaly state shows {int} alert(s) and the key paused")
    public void theStateShowsAlertsAndPaused(int alerts) throws InterruptedException {
        assertState(alerts, true);
    }

    @Then("the key's spend anomaly state shows {int} alert(s) and the key not paused")
    public void theStateShowsAlertsAndNotPaused(int alerts) throws InterruptedException {
        assertState(alerts, false);
    }

    @Then("the last spend anomaly response status is {int}")
    public void theLastResponseStatusIs(int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    }

    @Then("the last spend anomaly response status is {int} with error {string}")
    public void theLastResponseStatusIsWithError(int status, String error) {
        theLastResponseStatusIs(status);
        assertThat(JSON.readTree(response.body()).get("title").asText()).isEqualTo(error);
    }

    private void assertState(int alerts, boolean paused) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode state = JSON.readTree(AcceptanceEnvironment.adminGet("/admin/api-keys/" + key.id() + "/spend-anomaly").body());
            if (state.path("alert_count").asInt() == alerts && state.path("paused").asBoolean() == paused) {
                return;
            }
            Thread.sleep(100);
        }
        HttpResponse<String> read = AcceptanceEnvironment.adminGet("/admin/api-keys/" + key.id() + "/spend-anomaly");
        assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
        JsonNode state = JSON.readTree(read.body());
        assertThat(state.get("alert_count").asInt()).as(read.body()).isEqualTo(alerts);
        assertThat(state.get("paused").asBoolean()).as(read.body()).isEqualTo(paused);
    }
}
