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
 * Providers that answer 429 with a {@code Retry-After}. Each scenario
 * has a route and an upstream model of its own, in
 * {@link AcceptanceEnvironment}, because a provider is left alone per
 * model, as a circuit breaker is kept.
 */
public class RetryAfterSteps {

    private final GatewayClient client = new GatewayClient();

    private HttpResponse<String> lastResponse;
    private long elapsedMillis;

    @After("@issue-188")
    public void letTheProvidersAnswerAgain() throws Exception {
        client.postJson(AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/reset", "{}");
        client.postJson(AcceptanceEnvironment.mockFallbackBaseUrl() + "/_mock/reset", "{}");
    }

    @Given("the primary provider is rate limited and asks to be left alone for {int} seconds")
    public void thePrimaryProviderIsRateLimited(int seconds) throws Exception {
        rateLimited(AcceptanceEnvironment.mockPrimaryBaseUrl(), seconds);
    }

    @Given("the fallback provider is rate limited and asks to be left alone for {int} seconds")
    public void theFallbackProviderIsRateLimited(int seconds) throws Exception {
        rateLimited(AcceptanceEnvironment.mockFallbackBaseUrl(), seconds);
    }

    @Given("the primary provider would answer again")
    public void thePrimaryProviderWouldAnswerAgain() throws Exception {
        client.postJson(AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/reset", "{}");
    }

    private void rateLimited(String provider, int seconds) throws Exception {
        client.postJson(provider + "/_mock/config", "{\"fail_mode\": \"429\", \"fail_rate\": 1.0, \"retry_after\": \"%d\"}".formatted(seconds));
    }

    @When("a client sends a chat completion request to the busy route {string}")
    public void aClientSendsAChatCompletionRequest(String route) throws Exception {
        send("/v1/chat/completions", """
                {"model": "%s", "messages": [{"role": "user", "content": "are you busy?"}]}
                """.formatted(route));
    }

    @When("a client sends a streaming chat completion request to the busy route {string}")
    public void aClientSendsAStreamingChatCompletionRequest(String route) throws Exception {
        send("/v1/chat/completions", """
                {"model": "%s", "messages": [{"role": "user", "content": "are you busy?"}], "stream": true}
                """.formatted(route));
    }

    @When("a client sends an embeddings request to the busy route {string}")
    public void aClientSendsAnEmbeddingsRequest(String route) throws Exception {
        send("/v1/embeddings", """
                {"model": "%s", "input": ["are you busy?"]}
                """.formatted(route));
    }

    private void send(String path, String body) throws Exception {
        long start = System.nanoTime();
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + path, body, null, Map.of("X-Aether-No-Cache", "true"));
        elapsedMillis = (System.nanoTime() - start) / 1_000_000L;
    }

    @Then("the busy request was served by {string} within {int} seconds")
    public void theBusyRequestWasServedBy(String provider, int seconds) {
        assertThat(lastResponse.statusCode()).as("status of %s", lastResponse.body()).isEqualTo(200);
        assertThat(lastResponse.headers().firstValue("X-Aether-Provider")).hasValue(provider);
        assertThat(elapsedMillis).as("time the gateway took to answer").isLessThan(seconds * 1000L);
    }

    @Then("the busy request failed with status {int} and error code {string}")
    public void theBusyRequestFailedWith(int status, String errorCode) {
        assertThat(lastResponse.statusCode()).as("status of %s", lastResponse.body()).isEqualTo(status);
        assertThat(lastResponse.body()).contains(errorCode);
    }

    @Then("the client is not told to wait")
    public void theClientIsNotToldToWait() {
        assertThat(lastResponse.headers().firstValue("Retry-After")).isEmpty();
    }

    @Then("the client is told to wait between {int} and {int} seconds")
    public void theClientIsToldToWaitBetween(int least, int most) {
        assertThat(lastResponse.headers().firstValue("Retry-After"))
                .hasValueSatisfying(wait -> assertThat(Integer.parseInt(wait)).isBetween(least, most));
    }

    @Then("the gateway asked the provider {int} times and waited at least {int} seconds")
    public void theGatewayAskedTheProviderAndWaited(int times, int seconds) {
        assertThat(lastResponse.headers().firstValue("X-Aether-Attempts")).hasValue(String.valueOf(times));
        assertThat(elapsedMillis).as("time the gateway took to answer").isGreaterThanOrEqualTo(seconds * 1000L);
    }
}
