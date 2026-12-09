package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.And;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #30: golden-case evaluation and the promotion gate, driven only through the admin API. */
public class PromptEvaluationSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Map<String, String> ADMIN_HEADERS = Map.of("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey());

    private final GatewayClient client = new GatewayClient();
    private String promptName;
    private HttpResponse<String> lastResponse;

    private static String admin(String path) {
        return AcceptanceEnvironment.gatewayBaseUrl() + "/admin" + path;
    }

    @Given("prompt {string} has a working version 1 and a broken version 2")
    public void promptHasAWorkingAndABrokenVersion(String name) throws Exception {
        promptName = name + "-" + UUID.randomUUID().toString().substring(0, 8);
        client.postJson(admin("/prompts"), "{\"name\": \"" + promptName + "\"}", null, ADMIN_HEADERS);
        client.postJson(admin("/prompts/" + promptName + "/versions"), """
                {"template": [{"role": "user", "content": "Translate {{word}}"}], "variables": ["word"]}
                """, null, ADMIN_HEADERS);
        client.postJson(admin("/prompts/" + promptName + "/versions"), """
                {"template": [{"role": "user", "content": "Translate the word"}], "variables": []}
                """, null, ADMIN_HEADERS);
    }

    @And("an evaluation suite for {string} whose cases expect the input word in the reply, with the promotion gate on")
    public void anEvaluationSuiteWithTheGateOn(String ignored) throws Exception {
        HttpResponse<String> response = client.putJson(admin("/prompts/" + promptName + "/evaluation"), """
                {"gate_required": true, "cases": [
                  {"name": "cat", "variables": {"word": "cat"}, "expect": {"type": "contains", "value": "cat"}},
                  {"name": "dog", "variables": {"word": "dog"}, "expect": {"type": "regex", "value": "Translate dog$"}}
                ]}
                """, ADMIN_HEADERS);
        assertThat(response.statusCode()).isEqualTo(200);
    }

    @When("version {int} of {string} is evaluated through the {string} route")
    public void versionIsEvaluated(int version, String ignored, String route) throws Exception {
        lastResponse = client.postJson(admin("/prompts/" + promptName + "/versions/" + version + "/evaluate"),
                "{\"model\": \"" + route + "\"}", null, ADMIN_HEADERS);
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(201);
    }

    @Then("the evaluation passes")
    public void theEvaluationPasses() {
        JsonNode run = JSON.readTree(lastResponse.body());
        assertThat(run.path("passed").asBoolean()).as(lastResponse.body()).isTrue();
        assertThat(run.path("score").asDouble()).isEqualTo(1.0);
    }

    @And("every case reports its latency and token counts")
    public void everyCaseReportsLatencyAndTokens() {
        JsonNode cases = JSON.readTree(lastResponse.body()).path("cases");
        assertThat(cases.size()).isEqualTo(2);
        cases.forEach(c -> {
            assertThat(c.has("latency_ms")).isTrue();
            assertThat(c.path("input_tokens").asInt()).isPositive();
            assertThat(c.path("output_tokens").asInt()).isPositive();
        });
    }

    @And("the stored run can be fetched by its id")
    public void theStoredRunCanBeFetched() throws Exception {
        String id = JSON.readTree(lastResponse.body()).path("id").asString();
        HttpResponse<String> stored = client.get(admin("/evaluations/" + id), ADMIN_HEADERS);
        assertThat(stored.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(stored.body()).path("prompt").asString()).isEqualTo(promptName);
    }

    @Then("the evaluation fails with a reason per case")
    public void theEvaluationFails() {
        JsonNode run = JSON.readTree(lastResponse.body());
        assertThat(run.path("passed").asBoolean()).isFalse();
        assertThat(run.path("cases").path(0).path("failure").asString()).isNotBlank();
    }

    @And("promoting version {int} to {string} succeeds")
    public void promotingSucceeds(int version, String alias) throws Exception {
        HttpResponse<String> response = promote(version, alias);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    @And("promoting version {int} to {string} is refused by the evaluation gate")
    public void promotingIsRefused(int version, String alias) throws Exception {
        HttpResponse<String> response = promote(version, alias);
        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(JSON.readTree(response.body()).path("title").asString()).isEqualTo("evaluation_gate_failed");
    }

    private HttpResponse<String> promote(int version, String alias) throws Exception {
        return client.putJson(admin("/prompts/" + promptName + "/aliases/" + alias), "{\"version\": " + version + "}", ADMIN_HEADERS);
    }

    @Given("an evaluation suite for {string} with a judge case and a JSON-schema case")
    public void aSuiteWithJudgeAndSchemaCases(String ignored) throws Exception {
        HttpResponse<String> response = client.putJson(admin("/prompts/" + promptName + "/evaluation"), """
                {"cases": [
                  {"name": "polite", "variables": {"word": "cat"}, "expect": {"type": "judge", "value": "Mentions a cat politely"}},
                  {"name": "json", "variables": {"word": "dog"}, "expect": {"type": "json_schema", "value": "{\\"type\\": \\"object\\"}"}}
                ]}
                """, ADMIN_HEADERS);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    @When("version {int} of {string} is evaluated through the {string} route without a judge model")
    public void versionIsEvaluatedWithoutAJudge(int version, String ignored, String route) throws Exception {
        lastResponse = client.postJson(admin("/prompts/" + promptName + "/versions/" + version + "/evaluate"),
                "{\"model\": \"" + route + "\"}", null, ADMIN_HEADERS);
    }

    @Then("the run is rejected because no judge model is configured")
    public void theRunIsRejectedWithoutAJudge() {
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(400);
        assertThat(JSON.readTree(lastResponse.body()).path("detail").asString()).contains("judge model");
    }

    @When("version {int} of {string} is evaluated through the {string} route with the {string} route as judge")
    public void versionIsEvaluatedWithAJudge(int version, String ignored, String route, String judge) throws Exception {
        lastResponse = client.postJson(admin("/prompts/" + promptName + "/versions/" + version + "/evaluate"),
                "{\"model\": \"" + route + "\", \"judge_model\": \"" + judge + "\"}", null, ADMIN_HEADERS);
        assertThat(lastResponse.statusCode()).as(lastResponse.body()).isEqualTo(201);
    }

    @Then("the judge case shows the judge route was asked with the rubric and the output")
    public void theJudgeWasAsked() {
        JsonNode judged = JSON.readTree(lastResponse.body()).path("cases").path(0);
        assertThat(judged.path("name").asString()).isEqualTo("polite");
        assertThat(judged.path("passed").asBoolean()).isFalse();
        assertThat(judged.path("failure").asString())
                .startsWith("judge: the judge did not answer PASS or FAIL: Echo: Rubric:")
                .contains("Mentions a cat politely")
                .contains("Echo: Translate cat");
    }

    @And("the JSON-schema case fails because the reply is not JSON")
    public void theSchemaCaseFails() {
        JsonNode schemaCase = JSON.readTree(lastResponse.body()).path("cases").path(1);
        assertThat(schemaCase.path("passed").asBoolean()).isFalse();
        assertThat(schemaCase.path("failure").asString()).startsWith("output is not JSON");
    }
}
