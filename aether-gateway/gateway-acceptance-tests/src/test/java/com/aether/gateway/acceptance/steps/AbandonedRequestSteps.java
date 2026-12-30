package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** A client that hangs up while the gateway is still waiting for the provider. */
public class AbandonedRequestSteps {

    private final GatewayClient client = new GatewayClient();
    private String key;

    @After("@issue-254")
    public void letThePrimaryProviderAnswerAgain() throws Exception {
        client.postJson(AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/reset", "{}");
    }

    @Given("the primary provider sits on every request for {int} seconds")
    public void thePrimaryProviderSitsOnEveryRequestFor(int seconds) throws Exception {
        client.postJson(AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/config",
                "{\"latency_ms\": %d}".formatted(seconds * 1000L));
    }

    @Given("an API key that allows one request at a time")
    public void anApiKeyThatAllowsOneRequestAtATime() {
        key = AcceptanceEnvironment.createApiKey(null, 1, null);
    }

    @When("a client using that key asks the route {string} at {string} and disconnects after {int} milliseconds")
    public void aClientAsksTheRouteAndDisconnects(String route, String path, int millis) throws Exception {
        String question = path.equals("/v1/embeddings")
                ? "\"input\": [\"are you there?\"]"
                : "\"max_tokens\": 50, \"stream\": %s, \"messages\": [{\"role\": \"user\", \"content\": \"are you there?\"}]"
                        .formatted(route.equals("impatient-stream"));
        var request = HttpRequest.newBuilder(URI.create(AcceptanceEnvironment.gatewayBaseUrl() + path))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + key)
                .header("X-Aether-No-Cache", "true")
                .POST(HttpRequest.BodyPublishers.ofString("{\"model\": \"%s\", %s}".formatted(route, question)))
                .build();
        try (HttpClient leaving = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
            var answer = leaving.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            Thread.sleep(millis);
            assertThat(answer).as("nothing has been answered yet").isNotDone();
            answer.cancel(true);
            leaving.shutdownNow();
        }
    }

    @Then("another request with that key succeeds within {int} seconds")
    public void anotherRequestWithThatKeySucceedsWithin(int seconds) throws Exception {
        letThePrimaryProviderAnswerAgain();
        long deadline = System.nanoTime() + seconds * 1_000_000_000L;
        HttpResponse<String> response;
        do {
            response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                    "{\"model\": \"mock\", \"messages\": [{\"role\": \"user\", \"content\": \"still me\"}]}", key,
                    Map.of("X-Aether-No-Cache", "true"));
            if (response.statusCode() == 429) {
                Thread.sleep(50);
            }
        } while (response.statusCode() == 429 && System.nanoTime() < deadline);
        assertThat(response.statusCode()).as("status of %s", response.body()).isEqualTo(200);
    }
}
