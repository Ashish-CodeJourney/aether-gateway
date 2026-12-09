package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class TieredRoutingSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayClient client = new GatewayClient();

    private HttpResponse<String> lastResponse;
    private Instant sentAt;

    @When("a client sends the easy prompt {string} to the {string} route")
    public void aClientSendsTheEasyPromptToTheRoute(String prompt, String alias) throws Exception {
        send(alias, prompt, Map.of());
    }

    @When("a client sends a prompt of {int} characters to the {string} route")
    public void aClientSendsAPromptOfCharactersToTheRoute(int length, String alias) throws Exception {
        send(alias, "a".repeat(length), Map.of());
    }

    @When("a client sends the easy prompt {string} to the {string} route forcing the {string} tier")
    public void aClientSendsTheEasyPromptForcingTheTier(String prompt, String alias, String tier) throws Exception {
        send(alias, prompt, Map.of("X-Aether-Tier", tier));
    }

    @When("a client streams the easy prompt {string} to the {string} route")
    public void aClientStreamsTheEasyPromptToTheRoute(String prompt, String alias) throws Exception {
        String body = """
                {"model": "%s", "messages": [{"role": "user", "content": "%s"}], "stream": true}
                """.formatted(alias, prompt);
        sentAt = Instant.now();
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, null, Map.of());
    }

    @Then("the stream's cost summary reports its estimated tier savings")
    public void theStreamsCostSummaryReportsItsEstimatedTierSavings() {
        assertThat(lastResponse.statusCode()).isEqualTo(200);
        JsonNode summary = lastResponse.body().lines()
                .filter(line -> line.startsWith("data:") && line.contains("\"aether\""))
                .map(line -> JSON.readTree(line.substring("data:".length()).trim()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no cost summary chunk in " + lastResponse.body()));
        assertThat(summary.path("aether").path("tier_savings_usd").isNumber()).as(summary.toString()).isTrue();
        assertThat(summary.path("aether").path("tier_savings_usd").decimalValue()).isNotNegative();
    }

    private void send(String alias, String prompt, Map<String, String> headers) throws Exception {
        String body = """
                {"model": "%s", "messages": [{"role": "user", "content": "%s"}]}
                """.formatted(alias, prompt);
        sentAt = Instant.now();
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, null, headers);
    }

    @Then("the response is served by the {string} tier through {string}")
    public void theResponseIsServedByTheTierThrough(String tier, String provider) {
        assertThat(lastResponse.statusCode()).isEqualTo(200);
        assertThat(lastResponse.headers().firstValue("X-Aether-Tier")).contains(tier);
        assertThat(lastResponse.headers().firstValue("X-Aether-Provider")).contains(provider);
    }

    @Then("the response is served by the {string} tier")
    public void theResponseIsServedByTheTier(String tier) {
        assertThat(lastResponse.statusCode()).isEqualTo(200);
        assertThat(lastResponse.headers().firstValue("X-Aether-Tier")).contains(tier);
    }

    @Then("the classifier's choice is reported as {string}")
    public void theClassifiersChoiceIsReportedAs(String tier) {
        assertThat(lastResponse.headers().firstValue("X-Aether-Tier-Classified")).contains(tier);
    }

    @Then("the request log records route {string} served by the {string} tier with {string} classified")
    public void theRequestLogRecordsTheTiers(String alias, String tier, String classified) {
        Map<String, Object> entry = AcceptanceEnvironment.mostRecentRequestLogEntryCreatedAfter(sentAt.minusMillis(1));
        assertThat(entry.get("route_alias")).isEqualTo(alias);
        assertThat(entry.get("tier")).isEqualTo(tier);
        assertThat(entry.get("tier_classified")).isEqualTo(classified);
    }

    @Then("the response reports its estimated tier savings")
    public void theResponseReportsItsEstimatedTierSavings() {
        assertThat(lastResponse.headers().firstValue("X-Aether-Tier-Savings-USD"))
                .hasValueSatisfying(saved -> assertThat(new java.math.BigDecimal(saved)).isNotNegative());
    }

    @Then("the admin costs report the {string} route with at least {int} cheap-tier request")
    public void theAdminCostsReportTheRoute(String alias, int cheapRequests) {
        HttpResponse<String> response = AcceptanceEnvironment.adminGet("/admin/costs");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        JsonNode routes = JSON.readTree(response.body()).path("tiering").path("routes");
        JsonNode route = java.util.stream.StreamSupport.stream(routes.spliterator(), false)
                .filter(r -> alias.equals(r.path("route").asString()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no tiering entry for " + alias + " in " + response.body()));
        assertThat(route.path("cheap_requests").asLong()).as(response.body()).isGreaterThanOrEqualTo(cheapRequests);
        assertThat(route.has("estimated_savings_usd")).isTrue();
    }
}
