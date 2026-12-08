package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

public class AbSplitSteps {

    private static final String ARM_HEADER = "X-Aether-AB-Arm";

    private final GatewayClient client = new GatewayClient();
    private final Map<String, List<HttpResponse<String>>> responsesBySession = new LinkedHashMap<>();
    private Instant sentAt;

    private HttpResponse<String> send(String alias, String sessionId) throws Exception {
        String body = """
                {"model": "%s", "messages": [{"role": "user", "content": "Which arm am I on?"}]}
                """.formatted(alias);
        HttpResponse<String> response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, null,
                Map.of("X-Aether-Session-Id", sessionId, "X-Aether-No-Cache", "true"));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return response;
    }

    private void sendFromClients(int clients, int requestsEach, String alias) throws Exception {
        String run = UUID.randomUUID().toString().substring(0, 8);
        for (int c = 0; c < clients; c++) {
            String sessionId = "ab-" + run + "-" + c;
            List<HttpResponse<String>> responses = new ArrayList<>();
            for (int r = 0; r < requestsEach; r++) {
                responses.add(send(alias, sessionId));
            }
            responsesBySession.put(sessionId, responses);
        }
    }

    private List<HttpResponse<String>> allResponses() {
        return responsesBySession.values().stream().flatMap(List::stream).toList();
    }

    @When("{int} clients with different sessions each send a request to the {string} route")
    public void clientsEachSendARequest(int clients, String alias) throws Exception {
        sendFromClients(clients, 1, alias);
    }

    @When("{int} clients with different sessions each send {int} requests to the {string} route")
    public void clientsEachSendRequests(int clients, int requestsEach, String alias) throws Exception {
        sendFromClients(clients, requestsEach, alias);
    }

    @When("a client with session {string} sends a request to the {string} route")
    public void aClientWithSessionSendsARequest(String sessionId, String alias) throws Exception {
        sentAt = Instant.now();
        responsesBySession.put(sessionId, List.of(send(alias, sessionId)));
    }

    @Then("some clients are served by the {string} arm through {string}")
    public void someClientsAreServedByTheArmThrough(String arm, String provider) {
        List<HttpResponse<String>> onArm = allResponses().stream()
                .filter(r -> r.headers().firstValue(ARM_HEADER).orElse("").equals(arm))
                .toList();
        assertThat(onArm).isNotEmpty();
        assertThat(onArm).allSatisfy(r -> assertThat(r.headers().firstValue("X-Aether-Provider")).contains(provider));
    }

    @Then("every client is served by the same arm on each of its requests")
    public void everyClientIsServedByTheSameArm() {
        responsesBySession.forEach((session, responses) -> assertThat(responses.stream()
                .map(r -> r.headers().firstValue(ARM_HEADER).orElseThrow())
                .distinct()
                .toList()).as("arms seen by session " + session).hasSize(1));
    }

    @Then("the request log records route {string} served by the arm reported to the client")
    public void theRequestLogRecordsTheArm(String alias) {
        String reportedArm = allResponses().getFirst().headers().firstValue(ARM_HEADER).orElseThrow();
        Map<String, Object> entry = AcceptanceEnvironment.mostRecentRequestLogEntryCreatedAfter(sentAt.minusMillis(1));
        assertThat(entry.get("route_alias")).isEqualTo(alias);
        assertThat(entry.get("ab_arm")).isEqualTo(reportedArm);
    }
}
