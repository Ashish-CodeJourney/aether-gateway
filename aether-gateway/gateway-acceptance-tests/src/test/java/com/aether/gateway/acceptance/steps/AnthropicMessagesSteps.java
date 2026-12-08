package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

public class AnthropicMessagesSteps {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    private String apiKey;
    private HttpResponse<String> lastResponse;
    private List<String> eventNames;
    private List<JsonNode> eventData;

    private record SseEvent(String name, JsonNode data) {
    }

    private static String messagesRequest(String model, boolean stream) {
        return """
                {"model":"%s","max_tokens":256,"stream":%s,"system":"You are terse.",
                 "messages":[{"role":"user","content":[{"type":"text","text":"Say hello"}]}]}
                """.formatted(model, stream);
    }

    private HttpResponse<String> post(String body) throws Exception {
        return post("/v1/messages", body);
    }

    private HttpResponse<String> post(String path, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(AcceptanceEnvironment.gatewayBaseUrl() + path))
                .header("Content-Type", "application/json")
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode body() {
        return objectMapper.readTree(lastResponse.body());
    }

    @Given("an Anthropic client holds a valid gateway API key")
    public void anAnthropicClientHoldsAValidGatewayApiKey() {
        apiKey = AcceptanceEnvironment.createApiKey(null, null, null);
    }

    @When("the Anthropic client sends a Messages request for model {string}")
    public void theAnthropicClientSendsAMessagesRequestForModel(String model) throws Exception {
        lastResponse = post(messagesRequest(model, false));
    }

    @When("the Anthropic client streams a Messages request for model {string}")
    public void theAnthropicClientStreamsAMessagesRequestForModel(String model) throws Exception {
        lastResponse = post(messagesRequest(model, true));
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(200);
        List<SseEvent> events = parseEvents(lastResponse.body());
        eventNames = events.stream().map(SseEvent::name).toList();
        eventData = events.stream().map(SseEvent::data).toList();
    }

    @When("the Anthropic client offers the {string} tool in a Messages request")
    public void theAnthropicClientOffersTheToolInAMessagesRequest(String toolName) throws Exception {
        lastResponse = post("""
                {"model":"mock","max_tokens":256,"tool_choice":{"type":"auto"},
                 "tools":[{"name":"%s","description":"Look up the weather",
                           "input_schema":{"type":"object","properties":{"location":{"type":"string"}},"required":["location"]}}],
                 "messages":[{"role":"user","content":"What is the weather like?"}]}
                """.formatted(toolName));
    }

    @When("the Anthropic client counts the tokens of a Messages request for model {string}")
    public void theAnthropicClientCountsTheTokensOfAMessagesRequestForModel(String model) throws Exception {
        lastResponse = post("/v1/messages/count_tokens", messagesRequest(model, false));
    }

    @Then("the reply reports a positive input token count")
    public void theReplyReportsAPositiveInputTokenCount() {
        assertThat(body().get("input_tokens").asInt()).isPositive();
    }

    @Then("the token count is marked as {string}")
    public void theTokenCountIsMarkedAs(String source) {
        assertThat(lastResponse.headers().firstValue("X-Aether-Token-Count")).contains(source);
    }

    @When("the Anthropic client sends a Messages request with no messages")
    public void theAnthropicClientSendsAMessagesRequestWithNoMessages() throws Exception {
        lastResponse = post("{\"model\":\"mock\",\"max_tokens\":16,\"messages\":[]}");
    }

    @When("the Anthropic client sends a Messages request whose body is not JSON")
    public void theAnthropicClientSendsAMessagesRequestWhoseBodyIsNotJson() throws Exception {
        lastResponse = post("{not json");
    }

    @Then("the Messages response status is {int}")
    public void theMessagesResponseStatusIs(int status) {
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(status);
    }

    @Then("the reply is an assistant message whose first text block starts with {string}")
    public void theReplyIsAnAssistantMessageWhoseFirstTextBlockStartsWith(String prefix) {
        JsonNode reply = body();
        assertThat(reply.get("type").asString()).isEqualTo("message");
        assertThat(reply.get("role").asString()).isEqualTo("assistant");
        assertThat(reply.get("content").get(0).get("type").asString()).isEqualTo("text");
        assertThat(reply.get("content").get(0).get("text").asString()).startsWith(prefix);
    }

    @Then("the reply stopped with reason {string} and reports token usage")
    public void theReplyStoppedWithReasonAndReportsTokenUsage(String reason) {
        JsonNode reply = body();
        assertThat(reply.get("stop_reason").asString()).isEqualTo(reason);
        assertThat(reply.get("usage").get("input_tokens").asInt()).isPositive();
        assertThat(reply.get("usage").get("output_tokens").asInt()).isPositive();
    }

    @Then("the Messages response carries the gateway's cost and cache headers")
    public void theMessagesResponseCarriesTheGatewaysCostAndCacheHeaders() {
        assertThat(lastResponse.headers().firstValue("X-Aether-Cache")).isPresent();
        assertThat(lastResponse.headers().firstValue("X-Aether-Cost-USD")).isPresent();
        assertThat(lastResponse.headers().firstValue("X-Aether-Quota-Remaining")).isPresent();
    }

    @Then("the stream's message_delta reports non-zero input and output tokens")
    public void theStreamsMessageDeltaReportsNonZeroInputAndOutputTokens() {
        JsonNode usage = eventData.get(eventNames.indexOf("message_delta")).path("usage");
        assertThat(usage.path("input_tokens").asInt()).as(usage.toString()).isPositive();
        assertThat(usage.path("output_tokens").asInt()).as(usage.toString()).isPositive();
    }

    @Then("the stream opens with {string} then {string}")
    public void theStreamOpensWithThen(String first, String second) {
        assertThat(eventNames).startsWith(first, second);
    }

    @Then("the stream's text deltas reassemble to text starting with {string}")
    public void theStreamsTextDeltasReassembleToTextStartingWith(String prefix) {
        String text = eventData.stream()
                .filter(data -> "content_block_delta".equals(data.path("type").asString("")))
                .map(data -> data.path("delta").path("text").asString(""))
                .collect(Collectors.joining());
        assertThat(text).startsWith(prefix);
    }

    @Then("the stream closes with {string} then {string}")
    public void theStreamClosesWithThen(String penultimate, String last) {
        assertThat(eventNames).endsWith(penultimate, last);
    }

    @Then("the reply stopped with reason {string} and calls {string} with input {}")
    public void theReplyStoppedWithReasonAndCallsWithInput(String reason, String toolName, String inputJson) {
        JsonNode reply = body();
        assertThat(reply.get("stop_reason").asString()).isEqualTo(reason);
        JsonNode toolUse = reply.get("content").valueStream()
                .filter(block -> "tool_use".equals(block.get("type").asString()))
                .findFirst()
                .orElseThrow();
        assertThat(toolUse.get("id").asString()).isNotBlank();
        assertThat(toolUse.get("name").asString()).isEqualTo(toolName);
        assertThat(toolUse.get("input")).isEqualTo(objectMapper.readTree(inputJson));
    }

    @Then("the Messages error type is {string}")
    public void theMessagesErrorTypeIs(String errorType) {
        assertThat(body().get("type").asString()).isEqualTo("error");
        assertThat(body().get("error").get("type").asString()).isEqualTo(errorType);
    }

    private List<SseEvent> parseEvents(String stream) {
        return java.util.Arrays.stream(stream.split("\n\n"))
                .map(String::strip)
                .filter(block -> !block.isEmpty())
                .map(this::parseEvent)
                .toList();
    }

    private SseEvent parseEvent(String block) {
        List<String> lines = block.lines().toList();
        String name = lines.stream().filter(l -> l.startsWith("event:")).map(l -> l.substring(6).strip()).findFirst().orElse("");
        String data = lines.stream().filter(l -> l.startsWith("data:")).map(l -> l.substring(5).strip()).collect(Collectors.joining());
        return new SseEvent(name, objectMapper.readTree(data));
    }
}
