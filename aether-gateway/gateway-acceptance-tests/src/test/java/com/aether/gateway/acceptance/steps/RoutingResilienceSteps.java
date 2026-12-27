package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.Before;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

public class RoutingResilienceSteps {

    private final GatewayClient client = new GatewayClient();

    private HttpResponse<String> lastResponse;
    private long elapsedMillis;

    @Before
    public void resetMockProvidersAndWarmUpConnections() throws Exception {
        client.postJson(AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/reset", "{}");
        client.postJson(AcceptanceEnvironment.mockFallbackBaseUrl() + "/_mock/reset", "{}");
        // Warm up the gateway's outbound connection pool to the mock
        // providers before any timed assertion: the very first real
        // request from a freshly-started JVM measurably includes
        // connection-pool/class-loading cold start (observed ~1.7s
        // during manual M2 verification, vs 10-100ms once warm), which
        // would make the 500ms exit-criterion assertion flaky for
        // reasons unrelated to the actual failover behaviour being
        // tested.
        String warmupBody = """
                {"model": "mock", "messages": [{"role": "user", "content": "warmup"}]}
                """;
        client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", warmupBody);
    }

    @Given("the mock provider is configured to fail every request with a 503")
    public void theMockProviderIsConfiguredToFailEveryRequestWithA503() throws Exception {
        client.postJson(
                AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/config",
                "{\"fail_mode\": \"503\", \"fail_rate\": 1.0}");
    }

    @Given("the mock provider is configured to fail every request with a 500")
    public void theMockProviderIsConfiguredToFailEveryRequestWithA500() throws Exception {
        client.postJson(
                AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/config",
                "{\"fail_mode\": \"500\", \"fail_rate\": 1.0}");
    }

    /**
     * An earlier scenario may have left the primary's circuit open, in
     * which case a request skips the primary and proves nothing about
     * how its failure is classified. Waits until the healthy primary
     * answers again, which also closes a half-open circuit.
     */
    @Given("the primary provider is taking chat traffic")
    public void thePrimaryProviderIsTakingChatTraffic() throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        int answeredInARow = 0;
        while (answeredInARow < 3) {
            assertThat(System.nanoTime()).as("the primary provider's circuit closes within 30 seconds").isLessThan(deadline);
            HttpResponse<String> response = uncachedChatCompletion("is the primary back?");
            boolean answeredByPrimary = response.headers().firstValue("X-Aether-Provider").filter("mock-primary"::equals).isPresent();
            answeredInARow = answeredByPrimary ? answeredInARow + 1 : 0;
            if (!answeredByPrimary) {
                Thread.sleep(500);
            }
        }
    }

    @When("a client sends an uncached chat completion request through the gateway")
    public void aClientSendsAnUncachedChatCompletionRequestThroughTheGateway() throws Exception {
        lastResponse = uncachedChatCompletion("hello, uncached");
    }

    private HttpResponse<String> uncachedChatCompletion(String content) throws Exception {
        String body = """
                {"model": "mock", "messages": [{"role": "user", "content": "%s"}]}
                """.formatted(content);
        return client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, null,
                java.util.Map.of("X-Aether-No-Cache", "true"));
    }

    @Then("the response was served by {string} after trying {string}")
    public void theResponseWasServedByAfterTrying(String servedBy, String triedFirst) {
        assertThat(lastResponse.headers().firstValue("X-Aether-Provider")).hasValue(servedBy);
        assertThat(lastResponse.headers().firstValue("X-Aether-Failover-Chain"))
                .hasValueSatisfying(chain -> assertThat(chain.split(",")).startsWith(triedFirst).contains(servedBy));
    }

    @When("a client sends a chat completion request through the gateway")
    public void aClientSendsAChatCompletionRequestThroughTheGateway() throws Exception {
        String body = """
                {"model": "mock", "messages": [{"role": "user", "content": "hello"}]}
                """;
        long start = System.nanoTime();
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body);
        elapsedMillis = (System.nanoTime() - start) / 1_000_000L;
    }

    @When("the routing policy is reloaded")
    public void theRoutingPolicyIsReloaded() throws Exception {
        HttpResponse<String> response = client.postJson(
                AcceptanceEnvironment.gatewayBaseUrl() + "/admin/routes/reload", "", null,
                java.util.Map.of("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey()));
        assertThat(response.statusCode()).isEqualTo(200);
    }

    @When("a client sends a streaming chat completion request through the gateway")
    public void aClientSendsAStreamingChatCompletionRequestThroughTheGateway() throws Exception {
        String body = """
                {"model": "mock", "messages": [{"role": "user", "content": "hello, streamed"}], "stream": true}
                """;
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body, null,
                java.util.Map.of("X-Aether-No-Cache", "true"));
    }

    @Then("the stream is delivered in full")
    public void theStreamIsDeliveredInFull() {
        assertThat(lastResponse.statusCode()).isEqualTo(200);
        assertThat(lastResponse.headers().firstValue("Content-Type"))
                .hasValueSatisfying(contentType -> assertThat(contentType).startsWith("text/event-stream"));
        assertThat(lastResponse.body()).contains("\"content\":\"Mock").contains("[DONE]");
    }

    @Then("the stream was served by {string} after {int} attempt(s)")
    public void theStreamWasServedByAfterAttempts(String provider, int attempts) {
        assertThat(lastResponse.headers().firstValue("X-Aether-Provider")).hasValue(provider);
        assertThat(lastResponse.headers().firstValue("X-Aether-Attempts")).hasValue(String.valueOf(attempts));
    }

    @Then("the response is successful")
    public void theResponseIsSuccessful() {
        assertThat(lastResponse.statusCode()).isEqualTo(200);
    }

    @Then("the response was returned within {int} milliseconds")
    public void theResponseWasReturnedWithinMilliseconds(int maxMillis) {
        assertThat(elapsedMillis)
                .as("gateway response time (%dms) for the M2 failover exit criterion", elapsedMillis)
                .isLessThan(maxMillis);
    }
}
