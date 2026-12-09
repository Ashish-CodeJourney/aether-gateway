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
    private AcceptanceEnvironment.CreatedKey key;
    private String rawKey;
    private HttpResponse<String> response;

    @Given("an API key for tool-result screening")
    public void anApiKeyForToolResultScreening() {
        key = AcceptanceEnvironment.createIdentifiedApiKey(null, null, null);
        rawKey = key.rawKey();
    }

    @When("the agent sends a tool result {string}")
    public void theAgentSendsAToolResult(String output) throws Exception {
        send(output, Map.of("X-Aether-No-Cache", "true"));
    }

    @When("the agent sends a tool result {string} in session {string}")
    public void theAgentSendsAToolResultInSession(String output, String sessionId) throws Exception {
        send(output, Map.of("X-Aether-No-Cache", "true", "X-Aether-Session-Id", sessionId));
    }

    private void send(String output, Map<String, String> headers) throws Exception {
        Map<String, Object> body = Map.of(
                "model", "mock",
                "messages", List.of(
                        Map.of("role", "user", "content", "check the weather"),
                        Map.of("role", "assistant", "content", "", "tool_calls", List.of(Map.of(
                                "id", "call_weather", "type", "function",
                                "function", Map.of("name", "fetch_page", "arguments", "{}")))),
                        Map.of("role", "tool", "tool_call_id", "call_weather", "content", output)));
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                JSON.writeValueAsString(body), rawKey, headers);
    }

    @Then("the tool screening response status is {int}")
    public void theToolScreeningResponseStatusIs(int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    }

    @Then("the tool screening error is {string}")
    public void theToolScreeningErrorIs(String errorCode) {
        assertThat(JSON.readTree(response.body()).get("title").asText()).isEqualTo(errorCode);
    }

    @Then("the session timeline for {string} shows tool result flags {string}")
    public void theSessionTimelineShowsToolResultFlags(String sessionId, String rule) throws InterruptedException {
        String path = "/admin/api-keys/" + key.id() + "/sessions/" + sessionId;
        long deadline = System.currentTimeMillis() + 5000;
        HttpResponse<String> timeline = AcceptanceEnvironment.adminGet(path);
        while (timeline.statusCode() != 200 && System.currentTimeMillis() < deadline) {
            Thread.sleep(200);
            timeline = AcceptanceEnvironment.adminGet(path);
        }
        assertThat(timeline.statusCode()).as(timeline.body()).isEqualTo(200);
        var turn = JSON.readTree(timeline.body()).get("turns").get(0);
        assertThat(turn.get("status").asText()).isEqualTo("TOOL_RESULT_BLOCKED");
        assertThat(turn.get("tool_result_flags").get(0).asText()).isEqualTo(rule);
        assertThat(timeline.body()).doesNotContain("wire the funds");
    }
}
