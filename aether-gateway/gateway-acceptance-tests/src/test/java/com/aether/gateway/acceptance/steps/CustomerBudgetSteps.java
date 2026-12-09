package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class CustomerBudgetSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayClient client = new GatewayClient();
    private AcceptanceEnvironment.CreatedKey key;
    private HttpResponse<String> response;

    @Given("an API key whose customers have a default monthly budget of {int} dollars and {string} has {int} dollars")
    public void anApiKeyWithCustomerBudgets(int defaultUsd, String customer, int customerUsd) {
        key = AcceptanceEnvironment.createApiKeyWithId(null, null, null);
        String body = JSON.writeValueAsString(Map.of("default_monthly_usd", defaultUsd, "overrides", Map.of(customer, customerUsd)));
        HttpResponse<String> stored = AcceptanceEnvironment.adminPut("/admin/api-keys/" + key.id() + "/customer-budgets", body);
        assertThat(stored.statusCode()).as(stored.body()).isEqualTo(200);
    }

    @When("the key sends a chat completion for customer {string}")
    public void theKeySendsAChatCompletionForCustomer(String customer) throws Exception {
        send(customer);
    }

    @When("the key sends a chat completion without a customer")
    public void theKeySendsAChatCompletionWithoutACustomer() throws Exception {
        send(null);
    }

    private void send(String customer) throws Exception {
        String body = JSON.writeValueAsString(Map.of("model", "mock", "messages", List.of(Map.of("role", "user", "content", "hello"))));
        Map<String, String> headers = new HashMap<>(Map.of("X-Aether-No-Cache", "true"));
        if (customer != null) {
            headers.put("X-Aether-Customer-Id", customer);
        }
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, key.rawKey(), headers);
    }

    @Then("the customer budget response status is {int}")
    public void theResponseStatusIs(int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    }

    @Then("the customer budget error is {string}")
    public void theErrorIs(String errorCode) {
        assertThat(JSON.readTree(response.body()).get("title").asText()).isEqualTo(errorCode);
    }
}
