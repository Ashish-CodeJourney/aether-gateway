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
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

public class ResponsesApiSteps {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private String apiKey;
    private HttpResponse<String> lastResponse;
    private List<JsonNode> events;

    private HttpResponse<String> post(String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/responses"))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode body() {
        return objectMapper.readTree(lastResponse.body());
    }

    @Given("a Responses API client holds a valid gateway API key")
    public void aResponsesApiClientHoldsAValidGatewayApiKey() {
        apiKey = AcceptanceEnvironment.createApiKey(null, null, null);
    }

    @When("the Responses API client sends input {string} to model {string}")
    public void theResponsesApiClientSendsInputToModel(String input, String model) throws Exception {
        lastResponse = post("{\"model\":\"%s\",\"instructions\":\"You are terse.\",\"input\":\"%s\"}".formatted(model, input));
    }

    @When("the Responses API client streams input {string} to model {string}")
    public void theResponsesApiClientStreamsInputToModel(String input, String model) throws Exception {
        lastResponse = post("{\"model\":\"%s\",\"input\":\"%s\",\"stream\":true}".formatted(model, input));
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(200);
        events = Arrays.stream(lastResponse.body().split("\n\n"))
                .map(String::strip)
                .filter(block -> !block.isEmpty())
                .map(block -> block.lines().filter(line -> line.startsWith("data:"))
                        .map(line -> line.substring(5).strip()).collect(Collectors.joining()))
                .map(objectMapper::readTree)
                .toList();
    }

    @When("the Responses API client sends a request with a previous_response_id")
    public void theResponsesApiClientSendsARequestWithAPreviousResponseId() throws Exception {
        lastResponse = post("{\"model\":\"mock\",\"input\":\"Hi\",\"previous_response_id\":\"resp_123\"}");
    }

    @Then("the Responses API status is {int}")
    public void theResponsesApiStatusIs(int status) {
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(status);
    }

    @Then("the response is completed with output text starting with {string}")
    public void theResponseIsCompletedWithOutputTextStartingWith(String prefix) {
        JsonNode response = body();
        assertThat(response.path("object").asString()).isEqualTo("response");
        assertThat(response.path("status").asString()).isEqualTo("completed");
        assertThat(response.at("/output/0/content/0/text").asString()).startsWith(prefix);
    }

    @Then("the response reports input and output token usage")
    public void theResponseReportsInputAndOutputTokenUsage() {
        JsonNode usage = body().path("usage");
        assertThat(usage.path("input_tokens").asInt()).as(usage.toString()).isPositive();
        assertThat(usage.path("output_tokens").asInt()).as(usage.toString()).isPositive();
    }

    @Then("the Responses API reply carries the gateway's cost header")
    public void theResponsesApiReplyCarriesTheGatewaysCostHeader() {
        assertThat(lastResponse.headers().firstValue("X-Aether-Cost-USD")).isPresent();
    }

    @Then("the Responses API stream opens with {string} and ends with {string}")
    public void theResponsesApiStreamOpensWithAndEndsWith(String first, String last) {
        assertThat(events.getFirst().path("type").asString()).isEqualTo(first);
        assertThat(events.getLast().path("type").asString()).isEqualTo(last);
    }

    @Then("the streamed output text starts with {string}")
    public void theStreamedOutputTextStartsWith(String prefix) {
        String text = events.stream()
                .filter(event -> "response.output_text.delta".equals(event.path("type").asString()))
                .map(event -> event.path("delta").asString())
                .collect(Collectors.joining());
        assertThat(text).startsWith(prefix);
    }

    @Then("the Responses API error type is {string}")
    public void theResponsesApiErrorTypeIs(String type) {
        assertThat(body().at("/error/type").asString()).isEqualTo(type);
    }
}
