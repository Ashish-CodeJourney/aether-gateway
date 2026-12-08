package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

public class AgentSessionSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SESSION_COST_HEADER = "X-Aether-Session-Cost-USD";

    private final GatewayClient client = new GatewayClient();
    private final List<HttpResponse<String>> turns = new ArrayList<>();
    private AcceptanceEnvironment.CreatedKey key;
    private HttpResponse<String> lastTurn;

    private static String userTurnBody() {
        return """
                {"model": "mock", "messages": [{"role": "user", "content": "plan the next step"}]}
                """;
    }

    private HttpResponse<String> sendTurn(String sessionId, String body) throws Exception {
        return client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, key.rawKey(),
                Map.of("X-Aether-Session-Id", sessionId, "X-Aether-No-Cache", "true"));
    }

    private void putSessionLimits(String json) {
        HttpResponse<String> response = AcceptanceEnvironment.adminPut("/admin/api-keys/" + key.id() + "/session-limits", json);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    private JsonNode adminJson(String path) {
        HttpResponse<String> response = AcceptanceEnvironment.adminGet(path);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private JsonNode awaitAdminJson(String path, java.util.function.Predicate<JsonNode> ready) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        JsonNode latest = adminJson(path);
        while (!ready.test(latest) && System.currentTimeMillis() < deadline) {
            Thread.sleep(200);
            latest = adminJson(path);
        }
        return latest;
    }

    private static BigDecimal sessionCostOf(HttpResponse<String> response) {
        return new BigDecimal(response.headers().firstValue(SESSION_COST_HEADER)
                .orElseThrow(() -> new AssertionError("no " + SESSION_COST_HEADER + " header in " + response.headers().map())));
    }

    @Given("an API key for agent sessions")
    public void anApiKeyForAgentSessions() {
        key = AcceptanceEnvironment.createIdentifiedApiKey(null, null, null);
        turns.clear();
    }

    @Given("the operator caps sessions for that key at {int} turns")
    public void theOperatorCapsSessionsAtTurns(int maxTurns) {
        putSessionLimits("{\"max_turns\": %d}".formatted(maxTurns));
    }

    @Given("the operator caps session spend for that key at {string} USD")
    public void theOperatorCapsSessionSpend(String maxSpendUsd) {
        putSessionLimits("{\"max_spend_usd\": %s}".formatted(maxSpendUsd));
    }

    @When("the agent sends {int} turns in session {string}")
    public void theAgentSendsTurns(int count, String sessionId) throws Exception {
        turns.clear();
        for (int i = 0; i < count; i++) {
            turns.add(sendTurn(sessionId, userTurnBody()));
        }
    }

    @When("the agent sends a turn in session {string}")
    public void theAgentSendsATurn(String sessionId) throws Exception {
        lastTurn = sendTurn(sessionId, userTurnBody());
    }

    @When("the agent sends a turn in session {string} whose history repeats the same {string} call {int} times")
    public void theAgentSendsALoopingTurn(String sessionId, String toolName, int repetitions) throws Exception {
        String history = IntStream.range(0, repetitions)
                .mapToObj(i -> """
                        {"role":"assistant","content":null,"tool_calls":[{"id":"call_%1$d","type":"function","function":{"name":"%2$s","arguments":"{\\"location\\":\\"mock-city\\"}"}}]},
                        {"role":"tool","tool_call_id":"call_%1$d","content":"18C and sunny"}""".formatted(i, toolName))
                .collect(Collectors.joining(","));
        String body = """
                {"model":"mock","messages":[{"role":"user","content":"what is the weather"},%s]}
                """.formatted(history);
        lastTurn = sendTurn(sessionId, body);
    }

    @When("the agent streams a turn in session {string}")
    public void theAgentStreamsATurn(String sessionId) throws Exception {
        lastTurn = sendTurn(sessionId, """
                {"model": "mock", "messages": [{"role": "user", "content": "plan the next step"}], "stream": true}
                """);
    }

    private JsonNode streamedCostSummary() {
        return lastTurn.body().lines()
                .filter(line -> line.startsWith("data:"))
                .map(line -> line.substring("data:".length()).trim())
                .filter(data -> !data.equals("[DONE]"))
                .map(JSON::readTree)
                .filter(chunk -> chunk.has("aether"))
                .reduce((first, second) -> second)
                .map(chunk -> chunk.get("aether"))
                .orElseThrow(() -> new AssertionError("no aether cost summary in " + lastTurn.body()));
    }

    @Then("the streamed turn ends with a cost summary before the end-of-stream marker")
    public void theStreamedTurnEndsWithACostSummary() {
        assertThat(lastTurn.statusCode()).as(lastTurn.body()).isEqualTo(200);
        String body = lastTurn.body();
        assertThat(body.indexOf("\"aether\"")).isPositive().isLessThan(body.indexOf("[DONE]"));
        assertThat(streamedCostSummary().get("cost_usd").decimalValue()).isPositive();
    }

    @Then("the streamed turn's session cost is greater than the first turn's")
    public void theStreamedTurnsSessionCostIsGreater() {
        assertThat(streamedCostSummary().get("session_cost_usd").decimalValue()).isGreaterThan(sessionCostOf(turns.get(0)));
    }

    @Then("every turn succeeds")
    public void everyTurnSucceeds() {
        assertThat(turns).allSatisfy(turn -> assertThat(turn.statusCode()).as(turn.body()).isEqualTo(200));
    }

    @Then("the second turn reports a session cost greater than the first")
    public void theSecondTurnReportsAGreaterSessionCost() {
        assertThat(sessionCostOf(turns.get(1))).isGreaterThan(sessionCostOf(turns.get(0)));
    }

    @Then("the operator sees session {string} with {int} turns and the cost the agent was told")
    public void theOperatorSeesTheSession(String sessionId, int expectedTurns) throws InterruptedException {
        String path = "/admin/api-keys/" + key.id() + "/sessions";
        JsonNode sessions = awaitAdminJson(path, json -> json.size() > 0 && json.get(0).get("turns").asInt() == expectedTurns);
        JsonNode session = sessions.get(0);
        assertThat(session.get("session_id").asText()).isEqualTo(sessionId);
        assertThat(session.get("turns").asInt()).isEqualTo(expectedTurns);
        assertThat(session.get("total_tokens").asLong()).isPositive();
        assertThat(session.get("cost_usd").decimalValue()).isEqualByComparingTo(sessionCostOf(turns.getLast()));
    }

    @Then("the session timeline for {string} lists {int} requests for model {string} in order")
    public void theSessionTimelineLists(String sessionId, int expected, String model) throws InterruptedException {
        JsonNode timeline = awaitAdminJson("/admin/api-keys/" + key.id() + "/sessions/" + sessionId,
                json -> json.get("turns").size() == expected);
        List<JsonNode> entries = StreamSupport.stream(timeline.get("turns").spliterator(), false).toList();
        assertThat(entries).hasSize(expected);
        assertThat(entries).allSatisfy(entry -> {
            assertThat(entry.get("model").asText()).isEqualTo(model);
            assertThat(entry.get("provider").asText()).isNotBlank();
        });
        assertThat(entries.get(0).get("created_at").asText()).isLessThanOrEqualTo(entries.get(1).get("created_at").asText());
    }

    @Then("the turn is rejected with status {int} and error {string}")
    public void theTurnIsRejected(int status, String errorCode) {
        assertThat(lastTurn.statusCode()).as(lastTurn.body()).isEqualTo(status);
        assertThat(JSON.readTree(lastTurn.body()).get("title").asText()).isEqualTo(errorCode);
    }

    @Then("a turn in a different session {string} still succeeds")
    public void aTurnInADifferentSessionStillSucceeds(String sessionId) throws Exception {
        assertThat(sendTurn(sessionId, userTurnBody()).statusCode()).isEqualTo(200);
    }

    @Then("the gateway exposes a session rejection metric for {string}")
    public void theGatewayExposesASessionRejectionMetric(String reason) throws Exception {
        HttpResponse<String> metrics = client.get(AcceptanceEnvironment.gatewayBaseUrl() + "/actuator/prometheus");
        assertThat(metrics.body()).containsPattern("aether_gateway_session_rejections_total\\{[^}]*reason=\"" + reason + "\"");
    }
}
