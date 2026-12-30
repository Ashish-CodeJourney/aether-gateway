package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

public class ShadowAndPromptAbSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ARM_HEADER = "X-Aether-AB-Arm";
    private static final Duration WAIT = Duration.ofSeconds(15);

    private final GatewayClient client = new GatewayClient();
    private final List<HttpResponse<String>> responses = new ArrayList<>();
    private final Map<String, List<HttpResponse<String>>> promptResponsesBySession = new LinkedHashMap<>();
    private String promptName;

    private HttpResponse<String> send(String alias, Map<String, String> headers) throws Exception {
        String body = """
                {"model": "%s", "messages": [{"role": "user", "content": "Shadow me %s"}]}
                """.formatted(alias, UUID.randomUUID());
        Map<String, String> all = new LinkedHashMap<>(headers);
        all.put("X-Aether-No-Cache", "true");
        HttpResponse<String> response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, null, all);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return response;
    }

    private static JsonNode adminJson(String path) {
        HttpResponse<String> response = AcceptanceEnvironment.adminGet(path);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return JSON.readTree(response.body());
    }

    private static JsonNode shadowRecords(String route) {
        return adminJson("/admin/experiments/shadow/" + route + "/records?limit=200");
    }

    private static JsonNode awaitShadowRecords(String route, Predicate<Integer> done) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        JsonNode records = shadowRecords(route);
        while (!done.test(records.size()) && System.nanoTime() < deadline) {
            pause();
            records = shadowRecords(route);
        }
        return records;
    }

    private static void pause() {
        try {
            Thread.sleep(200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    @When("a client sends {int} requests to the {string} route")
    public void aClientSendsRequests(int count, String alias) throws Exception {
        for (int i = 0; i < count; i++) {
            responses.add(send(alias, Map.of()));
        }
    }

    @Then("every response came from the route's own provider {string}")
    public void everyResponseCameFromTheRoutesProvider(String provider) {
        assertThat(responses).isNotEmpty().allSatisfy(r ->
                assertThat(r.headers().firstValue("X-Aether-Provider")).contains(provider));
    }

    @Then("between {int} and {int} shadow records exist for the {string} route against {string}")
    public void betweenShadowRecordsExist(int min, int max, String route, String candidate) {
        JsonNode records = awaitShadowRecords(route, size -> size >= min);
        pause();
        records = shadowRecords(route);
        assertThat(records.size()).isBetween(min, max);
        records.forEach(r -> assertThat(r.get("candidate_route").asText()).isEqualTo(candidate));
    }

    @Then("{int} shadow records exist for the {string} route against {string}")
    public void shadowRecordsExist(int count, String route, String candidate) {
        JsonNode records = awaitShadowRecords(route, size -> size >= count);
        assertThat(records.size()).isEqualTo(count);
        records.forEach(r -> {
            assertThat(r.get("candidate_route").asText()).isEqualTo(candidate);
            assertThat(r.get("status").asText()).isEqualTo("OK");
            assertThat(r.get("output").asText()).isNotBlank();
        });
    }

    @Then("no shadow records exist for the {string} route")
    public void noShadowRecordsExist(String route) {
        pause();
        pause();
        assertThat(shadowRecords(route).size()).isZero();
    }

    @Then("the experiments view lists the {string} route against {string} with {int} mirrored calls")
    public void theExperimentsViewListsTheShadow(String route, String candidate, int mirrored) {
        JsonNode shadow = StreamSupport.stream(adminJson("/admin/experiments").get("shadows").spliterator(), false)
                .filter(s -> route.equals(s.get("route").asText()))
                .findFirst()
                .orElseThrow();
        assertThat(shadow.get("candidate_route").asText()).isEqualTo(candidate);
        assertThat(shadow.get("mirrored").asInt()).isEqualTo(mirrored);
        assertThat(shadow.get("error_rate").asDouble()).isZero();
        assertThat(shadow.has("avg_latency_ms")).isTrue();
        assertThat(shadow.has("avg_primary_latency_ms")).isTrue();
        assertThat(shadow.has("cost_usd")).isTrue();
    }

    @Given("a prompt {string} with two versions")
    public void aPromptWithTwoVersions(String name) {
        promptName = name + "-" + UUID.randomUUID().toString().substring(0, 8);
        assertThat(AcceptanceEnvironment.adminPost("/admin/prompts", "{\"name\": \"" + promptName + "\"}").statusCode()).isLessThan(300);
        assertThat(AcceptanceEnvironment.adminPost("/admin/prompts/" + promptName + "/versions", """
                {"template": [{"role": "user", "content": "Greeting version one."}], "variables": []}
                """).statusCode()).isLessThan(300);
        assertThat(AcceptanceEnvironment.adminPost("/admin/prompts/" + promptName + "/versions", """
                {"template": [{"role": "user", "content": "Greeting version two."}], "variables": []}
                """).statusCode()).isLessThan(300);
    }

    @When("{int} clients with different sessions each send {int} requests for prompt {string} to the {string} route")
    public void clientsSendPromptRequests(int clients, int each, String ignoredName, String alias) throws Exception {
        for (int c = 0; c < clients; c++) {
            // The arm is a hash of the session: with fixed ids the split is the same on every run.
            String session = "prompt-ab-" + c;
            List<HttpResponse<String>> mine = new ArrayList<>();
            for (int r = 0; r < each; r++) {
                String body = """
                        {"model": "%s", "messages": []}
                        """.formatted(alias);
                HttpResponse<String> response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, null,
                        Map.of("X-Aether-Session-Id", session, "X-Aether-No-Cache", "true", "X-Aether-Prompt", promptName + "@production"));
                assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
                mine.add(response);
            }
            promptResponsesBySession.put(session, mine);
        }
    }

    @Then("clients on the {string} arm get prompt version {int} and clients on the {string} arm get version {int}")
    public void armsGetTheirPromptVersions(String firstArm, int firstVersion, String secondArm, int secondVersion) {
        List<HttpResponse<String>> all = promptResponsesBySession.values().stream().flatMap(List::stream).toList();
        Map<String, String> versionByArm = Map.of(firstArm, String.valueOf(firstVersion), secondArm, String.valueOf(secondVersion));
        assertThat(all).extracting(r -> r.headers().firstValue(ARM_HEADER).orElseThrow()).contains(firstArm, secondArm);
        assertThat(all).allSatisfy(r -> assertThat(r.headers().firstValue("X-Aether-Prompt-Version"))
                .contains(versionByArm.get(r.headers().firstValue(ARM_HEADER).orElseThrow())));
    }

    @Then("every prompt client is served by the same arm on each of its requests")
    public void everyPromptClientKeepsItsArm() {
        promptResponsesBySession.forEach((session, mine) -> assertThat(mine.stream()
                .map(r -> r.headers().firstValue(ARM_HEADER).orElseThrow())
                .distinct()
                .toList()).as("arms seen by session " + session).hasSize(1));
    }

    @Then("the experiments view lists requests, error rate, latency and cost for the arms of {string}")
    public void theExperimentsViewListsTheArms(String route) {
        List<JsonNode> arms = StreamSupport.stream(adminJson("/admin/experiments").get("ab_arms").spliterator(), false)
                .filter(a -> route.equals(a.get("route").asText()))
                .toList();
        assertThat(arms).extracting(a -> a.get("arm").asText()).contains("control", "candidate");
        assertThat(arms).allSatisfy(a -> {
            assertThat(a.get("requests").asLong()).isPositive();
            assertThat(a.has("error_rate")).isTrue();
            assertThat(a.has("avg_latency_ms")).isTrue();
            assertThat(a.has("cost_usd")).isTrue();
        });
    }
}
