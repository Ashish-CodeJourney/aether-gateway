package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class MultimodalSteps {

    private static final String SMALL_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newHttpClient();
    private HttpResponse<String> lastResponse;

    private HttpResponse<String> post(String path, String body, Map<String, String> headers) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(AcceptanceEnvironment.gatewayBaseUrl() + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        headers.forEach(request::header);
        return httpClient.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static Map<String, String> bearer() {
        return Map.of("Authorization", "Bearer " + AcceptanceEnvironment.createApiKey(null, null, null));
    }

    private static String openAiImageRequest(String base64Png) {
        return """
                {"model":"mock","messages":[{"role":"user","content":[
                  {"type":"text","text":"What is in this picture?"},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,%s"}}]}]}
                """.formatted(base64Png);
    }

    private JsonNode body() {
        return objectMapper.readTree(lastResponse.body());
    }

    @When("a client sends an OpenAI chat completion with 1 inline image")
    public void aClientSendsAnOpenAiChatCompletionWithAnInlineImage() throws Exception {
        lastResponse = post("/v1/chat/completions", openAiImageRequest(SMALL_PNG), bearer());
    }

    @When("a client sends an OpenAI chat completion with an {int} MiB inline image")
    public void aClientSendsAnOpenAiChatCompletionWithALargeInlineImage(int mebibytes) throws Exception {
        String large = Base64.getEncoder().encodeToString(new byte[mebibytes * 1024 * 1024]);
        lastResponse = post("/v1/chat/completions", openAiImageRequest(large), bearer());
    }

    @When("a client sends an Anthropic Messages request with 1 inline image")
    public void aClientSendsAnAnthropicMessagesRequestWithAnInlineImage() throws Exception {
        String body = """
                {"model":"mock","max_tokens":64,"messages":[{"role":"user","content":[
                  {"type":"image","source":{"type":"base64","media_type":"image/png","data":"%s"}},
                  {"type":"text","text":"What is in this picture?"}]}]}
                """.formatted(SMALL_PNG);
        lastResponse = post("/v1/messages", body, Map.of(
                "x-api-key", AcceptanceEnvironment.createApiKey(null, null, null), "anthropic-version", "2023-06-01"));
    }

    @When("a client sends a Responses request with 1 inline image")
    public void aClientSendsAResponsesRequestWithAnInlineImage() throws Exception {
        String body = """
                {"model":"mock","input":[{"role":"user","content":[
                  {"type":"input_text","text":"What is in this picture?"},
                  {"type":"input_image","image_url":"data:image/png;base64,%s"}]}]}
                """.formatted(SMALL_PNG);
        lastResponse = post("/v1/responses", body, bearer());
    }

    @Then("the multimodal response status is {int}")
    public void theMultimodalResponseStatusIs(int status) {
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(status);
    }

    @Then("the assistant reply reports {int} attachment")
    public void theAssistantReplyReportsAttachments(int count) {
        assertThat(body().at("/choices/0/message/content").asString()).endsWith("seeing " + count + " attachment(s)");
    }

    @Then("the Messages reply reports {int} attachment")
    public void theMessagesReplyReportsAttachments(int count) {
        assertThat(body().at("/content/0/text").asString()).endsWith("seeing " + count + " attachment(s)");
    }

    @Then("the Responses output reports {int} attachment")
    public void theResponsesOutputReportsAttachments(int count) {
        assertThat(body().at("/output/0/content/0/text").asString()).endsWith("seeing " + count + " attachment(s)");
    }

    @Then("the multimodal response bypassed the cache")
    public void theMultimodalResponseBypassedTheCache() {
        assertThat(lastResponse.headers().firstValue("X-Aether-Cache")).hasValue("BYPASS");
    }

    @Then("the multimodal error is {string}")
    public void theMultimodalErrorIs(String errorCode) {
        assertThat(body().path("title").asString()).as(lastResponse.body()).isEqualTo(errorCode);
    }
}
