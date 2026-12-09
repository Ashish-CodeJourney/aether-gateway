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

public class PayloadLimitsSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayClient client = new GatewayClient();
    private AcceptanceEnvironment.CreatedKey key;
    private HttpResponse<String> response;

    @Given("an API key whose payload limits are {}")
    public void anApiKeyWhosePayloadLimitsAre(String limitsJson) {
        key = AcceptanceEnvironment.createApiKeyWithId(null, null, null);
        HttpResponse<String> stored = AcceptanceEnvironment.adminPut("/admin/api-keys/" + key.id() + "/payload-limits", limitsJson);
        assertThat(stored.statusCode()).as(stored.body()).isEqualTo(200);
    }

    @When("the agent sends a conversation whose earlier tool result is {int} bytes")
    public void theAgentSendsAConversationWithAnEarlierToolResult(int bytes) throws Exception {
        Map<String, Object> body = Map.of(
                "model", "mock",
                "messages", List.of(
                        Map.of("role", "user", "content", "read the log"),
                        Map.of("role", "assistant", "content", "", "tool_calls", List.of(Map.of(
                                "id", "call_log", "type", "function",
                                "function", Map.of("name", "read_log", "arguments", "{}")))),
                        Map.of("role", "tool", "tool_call_id", "call_log", "content", "x".repeat(bytes)),
                        Map.of("role", "user", "content", "now summarise it")));
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                JSON.writeValueAsString(body), key.rawKey(), Map.of("X-Aether-No-Cache", "true"));
    }

    @When("the agent sends a conversation with two screenshots of {int} bytes each")
    public void theAgentSendsAConversationWithTwoScreenshots(int bytes) throws Exception {
        String dataUrl = "data:image/png;base64," + "A".repeat(bytes / 3 * 4);
        Map<String, Object> body = Map.of(
                "model", "mock",
                "messages", List.of(
                        screenshotTurn("what is on screen?", dataUrl),
                        Map.of("role", "assistant", "content", "a login form"),
                        screenshotTurn("and now?", dataUrl)));
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                JSON.writeValueAsString(body), key.rawKey(), Map.of("X-Aether-No-Cache", "true"));
    }

    @When("the agent sends a conversation of {int} messages to {string}")
    public void theAgentSendsAConversationOfMessagesTo(int count, String path) throws Exception {
        List<Map<String, Object>> messages = java.util.stream.IntStream.range(0, count)
                .<Map<String, Object>>mapToObj(i -> Map.of("role", i % 2 == 0 ? "user" : "assistant", "content", "message " + i))
                .toList();
        Map<String, Object> body = switch (path) {
            case "/v1/messages" -> Map.of("model", "mock", "max_tokens", 64, "messages", messages);
            case "/v1/responses" -> Map.of("model", "mock", "input", messages);
            default -> Map.of("model", "mock", "messages", messages);
        };
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + path,
                JSON.writeValueAsString(body), key.rawKey(), Map.of("X-Aether-No-Cache", "true", "x-api-key", key.rawKey(),
                        "anthropic-version", "2023-06-01"));
    }

    private static Map<String, Object> screenshotTurn(String text, String dataUrl) {
        return Map.of("role", "user", "content", List.of(
                Map.of("type", "text", "text", text),
                Map.of("type", "image_url", "image_url", Map.of("url", dataUrl))));
    }

    @Then("the payload limit response status is {int}")
    public void thePayloadLimitResponseStatusIs(int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    }

    @Then("the payload limit error is {string}")
    public void thePayloadLimitErrorIs(String errorCode) {
        assertThat(JSON.readTree(response.body()).get("title").asText()).isEqualTo(errorCode);
    }

    @Then("the response reports trimmed bytes greater than {int}")
    public void theResponseReportsTrimmedBytesGreaterThan(int bytes) {
        assertThat(response.headers().firstValue("X-Aether-Trimmed-Bytes"))
                .hasValueSatisfying(value -> assertThat(Long.parseLong(value)).isGreaterThan(bytes));
    }
}
