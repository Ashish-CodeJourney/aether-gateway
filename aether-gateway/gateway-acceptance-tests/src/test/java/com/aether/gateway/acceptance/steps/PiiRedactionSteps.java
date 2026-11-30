package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

public class PiiRedactionSteps {

    private static final Map<String, String> ADMIN_HEADERS = Map.of("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey());

    private final GatewayClient client = new GatewayClient();
    private final JsonMapper json = JsonMapper.builder().build();
    private String rawKey;
    private HttpResponse<String> lastResponse;

    @Given("an API key whose PII policy is {string}")
    public void anApiKeyWhosePiiPolicyIs(String mode) throws Exception {
        createKeyWithPolicy(Map.of("mode", mode));
    }

    @Given("an API key whose PII policy is {string} for categories {string}")
    public void anApiKeyWhosePiiPolicyIsForCategories(String mode, String categories) throws Exception {
        List<String> selected = Arrays.stream(categories.split(",")).map(String::trim).toList();
        createKeyWithPolicy(Map.of("mode", mode, "categories", selected));
    }

    private void createKeyWithPolicy(Map<String, Object> policy) throws Exception {
        Map<String, Object> keyBody = new HashMap<>();
        keyBody.put("name", "pii acceptance key");
        HttpResponse<String> created = client.postJson(
                AcceptanceEnvironment.gatewayBaseUrl() + "/admin/api-keys", json.writeValueAsString(keyBody), null, ADMIN_HEADERS);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        JsonNode createdBody = json.readTree(created.body());
        rawKey = createdBody.get("raw_key").asString();
        String keyId = createdBody.get("summary").get("id").asString();

        HttpResponse<String> updated = client.putJson(
                AcceptanceEnvironment.gatewayBaseUrl() + "/admin/api-keys/" + keyId + "/pii-policy",
                json.writeValueAsString(policy), ADMIN_HEADERS);
        assertThat(updated.statusCode()).as(updated.body()).isEqualTo(200);
    }

    @When("that key sends {string} to the {string} route")
    public void thatKeySendsToTheRoute(String prompt, String route) throws Exception {
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", chatBody(prompt, route, false), rawKey);
    }

    @When("that key streams {string} to the {string} route")
    public void thatKeyStreamsToTheRoute(String prompt, String route) throws Exception {
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", chatBody(prompt, route, true), rawKey);
    }

    private String chatBody(String prompt, String route, boolean stream) {
        return json.writeValueAsString(Map.of(
                "model", route,
                "stream", stream,
                "messages", List.of(Map.of("role", "user", "content", prompt))));
    }

    @Then("the PII-protected reply content is {string}")
    public void thePiiProtectedReplyContentIs(String expected) {
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(200);
        JsonNode message = json.readTree(lastResponse.body()).get("choices").get(0).get("message");
        assertThat(message.get("content").asString()).isEqualTo(expected);
    }

    @Then("the PII-protected reply was served with cache outcome {string}")
    public void thePiiProtectedReplyWasServedWithCacheOutcome(String outcome) {
        assertThat(lastResponse.headers().firstValue("X-Aether-Cache")).hasValue(outcome);
    }

    @Then("the PII-protected response is a {int} {string} error")
    public void thePiiProtectedResponseIsAnError(int status, String code) {
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(status);
        assertThat(json.readTree(lastResponse.body()).get("title").asString()).isEqualTo(code);
    }

    @Then("the PII-protected response does not mention {string}")
    public void thePiiProtectedResponseDoesNotMention(String value) {
        assertThat(lastResponse.body()).doesNotContain(value);
    }

    @Then("the streamed PII-protected content is {string}")
    public void theStreamedPiiProtectedContentIs(String expected) {
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(200);
        String content = lastResponse.body().lines()
                .filter(line -> line.startsWith("data:"))
                .map(line -> line.substring("data:".length()).trim())
                .filter(data -> data.startsWith("{"))
                .map(json::readTree)
                .map(chunk -> chunk.path("choices").path(0).path("delta").path("content"))
                .filter(JsonNode::isString)
                .map(JsonNode::asString)
                .collect(Collectors.joining());
        assertThat(content).isEqualTo(expected);
    }
}
