package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class ToolResultScreeningSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayClient client = new GatewayClient();
    private String rawKey;
    private HttpResponse<String> response;

    @Given("an API key for tool-result screening")
    public void anApiKeyForToolResultScreening() {
        rawKey = AcceptanceEnvironment.createApiKey(null, null, null);
    }

    @When("the agent sends a tool result {string}")
    public void theAgentSendsAToolResult(String output) throws Exception {
        Map<String, Object> body = Map.of(
                "model", "mock",
                "messages", List.of(
                        Map.of("role", "user", "content", "check the weather"),
                        Map.of("role", "assistant", "content", "", "tool_calls", List.of(Map.of(
                                "id", "call_weather", "type", "function",
                                "function", Map.of("name", "fetch_page", "arguments", "{}")))),
                        Map.of("role", "tool", "tool_call_id", "call_weather", "content", output)));
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                JSON.writeValueAsString(body), rawKey, Map.of("X-Aether-No-Cache", "true"));
    }

    @Then("the tool screening response status is {int}")
    public void theToolScreeningResponseStatusIs(int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    }

    @Then("the tool screening error is {string}")
    public void theToolScreeningErrorIs(String errorCode) {
        assertThat(JSON.readTree(response.body()).get("title").asText()).isEqualTo(errorCode);
    }
}
