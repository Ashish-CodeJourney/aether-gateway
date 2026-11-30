package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class BudgetForecastSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration FORECAST_WAIT = Duration.ofSeconds(15);

    private final GatewayClient client = new GatewayClient();
    private AcceptanceEnvironment.CreatedKey key;
    private JsonNode forecast;
    private HttpResponse<String> forecastResponse;

    @Given("an API key with a monthly token budget of {long} tokens")
    public void anApiKeyWithAMonthlyTokenBudget(long budget) {
        key = AcceptanceEnvironment.createApiKeyWithId(null, null, budget);
    }

    @When("that key sends a chat completion that is not served from cache")
    public void thatKeySendsAChatCompletion() throws Exception {
        String body = "{\"model\": \"mock\", \"messages\": [{\"role\": \"user\", \"content\": \"Budget forecast prompt " + Instant.now() + "\"}]}";
        var response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, key.rawKey(),
                Map.of("X-Aether-No-Cache", "true"));
        assertThat(response.statusCode()).isEqualTo(200);
    }

    @Then("the admin forecast for that key reports usage to date greater than zero")
    public void theAdminForecastReportsUsage() throws Exception {
        Instant deadline = Instant.now().plus(FORECAST_WAIT);
        do {
            forecast = readForecast();
            if (forecast.get("tokens_to_date").asLong() > 0) {
                return;
            }
            Thread.sleep(250);
        } while (Instant.now().isBefore(deadline));
        assertThat(forecast.get("tokens_to_date").asLong()).isPositive();
    }

    @Then("the forecast projects at least the usage to date by month end")
    public void theForecastProjectsAtLeastUsageToDate() {
        assertThat(forecast.get("projected_tokens").asLong()).isGreaterThanOrEqualTo(forecast.get("tokens_to_date").asLong());
    }

    @Then("the forecast reports a token budget of {long}")
    public void theForecastReportsATokenBudget(long budget) {
        assertThat(forecast.get("token_budget").asLong()).isEqualTo(budget);
    }

    @When("that key is used to read its own forecast")
    public void thatKeyIsUsedToReadItsOwnForecast() throws Exception {
        forecastResponse = client.get(forecastUrl(), Map.of("Authorization", "Bearer " + key.rawKey()));
    }

    @Then("the forecast request is refused with 401 or 403")
    public void theForecastRequestIsRefused() {
        assertThat(forecastResponse.statusCode()).isIn(401, 403);
    }

    private JsonNode readForecast() throws Exception {
        var response = client.get(forecastUrl(), Map.of("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey()));
        assertThat(response.statusCode()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private String forecastUrl() {
        return AcceptanceEnvironment.gatewayBaseUrl() + "/admin/keys/" + key.id() + "/forecast";
    }
}
