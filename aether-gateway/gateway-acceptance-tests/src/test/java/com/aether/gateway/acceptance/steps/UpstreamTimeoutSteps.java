package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #193: a provider that accepts a request and does not answer. The
 * routes these steps call are defined in {@link AcceptanceEnvironment}
 * with a one-second limit on the provider, and each uses an upstream
 * model name of its own so that the timeouts here do not open the
 * circuit breaker other scenarios rely on.
 */
public class UpstreamTimeoutSteps {

    private final GatewayClient client = new GatewayClient();

    private HttpResponse<String> lastResponse;
    private long elapsedMillis;

    @After("@issue-193")
    public void letThePrimaryProviderAnswerAgain() throws Exception {
        client.postJson(AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/reset", "{}");
    }

    @Given("the primary provider accepts requests and does not answer for {int} seconds")
    public void thePrimaryProviderAcceptsRequestsAndDoesNotAnswerFor(int seconds) throws Exception {
        client.postJson(AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/config",
                "{\"latency_ms\": %d}".formatted(seconds * 1000L));
    }

    @When("a client sends a chat completion request to the route {string}")
    public void aClientSendsAChatCompletionRequestToTheRoute(String route) throws Exception {
        send("/v1/chat/completions", """
                {"model": "%s", "messages": [{"role": "user", "content": "are you there?"}]}
                """.formatted(route));
    }

    @When("a client sends a streaming chat completion request to the route {string}")
    public void aClientSendsAStreamingChatCompletionRequestToTheRoute(String route) throws Exception {
        send("/v1/chat/completions", """
                {"model": "%s", "messages": [{"role": "user", "content": "are you there?"}], "stream": true}
                """.formatted(route));
    }

    @When("a client requests embeddings from the route {string}")
    public void aClientRequestsEmbeddingsFromTheRoute(String route) throws Exception {
        send("/v1/embeddings", """
                {"model": "%s", "input": ["are you there?"]}
                """.formatted(route));
    }

    private void send(String path, String body) throws Exception {
        long start = System.nanoTime();
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + path, body, null, Map.of("X-Aether-No-Cache", "true"));
        elapsedMillis = (System.nanoTime() - start) / 1_000_000L;
    }

    @Then("the impatient request succeeded within {int} seconds")
    public void theImpatientRequestSucceededWithin(int seconds) {
        assertThat(lastResponse.statusCode()).as("status of %s", lastResponse.body()).isEqualTo(200);
        assertThat(elapsedMillis).as("time the gateway took to answer").isLessThan(seconds * 1000L);
    }

    @Then("the impatient request was served by {string} after trying {string}")
    public void theImpatientRequestWasServedByAfterTrying(String servedBy, String triedFirst) {
        assertThat(lastResponse.headers().firstValue("X-Aether-Provider")).hasValue(servedBy);
        assertThat(lastResponse.headers().firstValue("X-Aether-Failover-Chain"))
                .hasValueSatisfying(chain -> assertThat(chain.split(",")).startsWith(triedFirst).contains(servedBy));
    }

    /** An embeddings response names who served it and how many calls that took, but carries no failover chain. */
    @Then("the impatient embeddings request was served by {string} after more than {int} attempt")
    public void theImpatientEmbeddingsRequestWasServedByAfterMoreThanAttempts(String servedBy, int attempts) {
        assertThat(lastResponse.headers().firstValue("X-Aether-Provider")).hasValue(servedBy);
        assertThat(lastResponse.headers().firstValue("X-Aether-Attempts"))
                .hasValueSatisfying(count -> assertThat(Integer.parseInt(count)).isGreaterThan(attempts));
    }

    @Then("the impatient stream is delivered in full")
    public void theImpatientStreamIsDeliveredInFull() {
        assertThat(lastResponse.headers().firstValue("Content-Type"))
                .hasValueSatisfying(contentType -> assertThat(contentType).startsWith("text/event-stream"));
        assertThat(lastResponse.body()).contains("\"content\":\"Mock").contains("[DONE]");
    }

    @Then("the impatient request failed within {int} seconds with status {int} and error code {string}")
    public void theImpatientRequestFailedWithinWithStatusAndErrorCode(int seconds, int status, String errorCode) {
        assertThat(lastResponse.statusCode()).as("status of %s", lastResponse.body()).isEqualTo(status);
        assertThat(lastResponse.body()).contains(errorCode).contains("timeouts.");
        assertThat(elapsedMillis).as("time the gateway took to answer").isLessThan(seconds * 1000L);
    }
}
