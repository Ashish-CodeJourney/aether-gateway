package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class TieredRoutingSteps {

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
}
