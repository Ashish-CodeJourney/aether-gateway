package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class IpAllowlistSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayClient client = new GatewayClient();
    private AcceptanceEnvironment.CreatedKey key;
    private HttpResponse<String> response;

    @Given("an API key with a monthly token budget of {long} whose IP allowlist is {string}")
    public void anApiKeyWithABudgetWhoseIpAllowlistIs(long budget, String entries) {
        key = AcceptanceEnvironment.createApiKeyWithId(null, null, budget);
        storeAllowlist(entries);
    }

    @Given("an API key whose IP allowlist is {string}")
    public void anApiKeyWhoseIpAllowlistIs(String entries) {
        key = AcceptanceEnvironment.createApiKeyWithId(null, null, null);
        storeAllowlist(entries);
    }

    private void storeAllowlist(String entries) {
        String body = JSON.writeValueAsString(Map.of("allowed_ips", Arrays.asList(entries.split(","))));
        HttpResponse<String> stored = AcceptanceEnvironment.adminPut("/admin/api-keys/" + key.id() + "/ip-allowlist", body);
        assertThat(stored.statusCode()).as(stored.body()).isEqualTo(200);
    }

    @When("the key sends a chat completion")
    public void theKeySendsAChatCompletion() throws Exception {
        String body = JSON.writeValueAsString(Map.of("model", "mock", "messages", List.of(Map.of("role", "user", "content", "hello"))));
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                body, key.rawKey(), Map.of("X-Aether-No-Cache", "true"));
    }

    @Then("the IP allowlist response status is {int}")
    public void theResponseStatusIs(int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    }

    @Then("the IP allowlist error is {string}")
    public void theErrorIs(String errorCode) {
        assertThat(JSON.readTree(response.body()).get("title").asText()).isEqualTo(errorCode);
    }
}
