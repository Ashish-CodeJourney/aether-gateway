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

/** Failures the mock provider is told to answer with. Each scenario has a route of its own, so its circuit breaker is its own too. */
public class FailureEdgeCaseSteps {

    private final GatewayClient client = new GatewayClient();

    private HttpResponse<String> lastResponse;

    @After("@issue-194")
    public void letThePrimaryProviderAnswerAgain() throws Exception {
        client.postJson(AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/reset", "{}");
    }

    @Given("the primary provider answers with the failure {string}")
    public void thePrimaryProviderFails(String mode) throws Exception {
        configure("{\"fail_mode\": \"" + mode + "\"}");
    }

    @Given("the primary provider sends {int} chunks and then fails with {string}")
    public void thePrimaryProviderFailsPartWay(int chunks, String mode) throws Exception {
        configure("{\"fail_mode\": \"" + mode + "\", \"truncate_at\": " + chunks + ", \"stream_delay_ms\": 50}");
    }

    @Given("the primary provider sends {int} chunks and then ends without a last chunk")
    public void thePrimaryProviderEndsEarly(int chunks) throws Exception {
        configure("{\"truncate_at\": " + chunks + "}");
    }

    private void configure(String controls) throws Exception {
        client.postJson(AcceptanceEnvironment.mockPrimaryBaseUrl() + "/_mock/config", controls);
    }

    @When("a client asks for a chat completion from the edge case route {string}")
    public void aClientAsksForAChatCompletion(String route) throws Exception {
        send(route, false);
    }

    @When("a client streams a chat completion from the edge case route {string}")
    public void aClientStreamsAChatCompletion(String route) throws Exception {
        send(route, true);
    }

    private void send(String route, boolean stream) throws Exception {
        lastResponse = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", """
                {"model": "%s", "messages": [{"role": "user", "content": "what happened to you?"}], "stream": %s}
                """.formatted(route, stream), null, Map.of("X-Aether-No-Cache", "true"));
    }

    @Then("the edge case request was served by {string}")
    public void wasServedBy(String provider) {
        assertThat(lastResponse.statusCode()).as("status of %s", lastResponse.body()).isEqualTo(200);
        assertThat(lastResponse.headers().firstValue("X-Aether-Provider")).hasValue(provider);
        assertThat(lastResponse.body()).doesNotContain("\"error\"");
    }

    @Then("the edge case request failed with status {int} and error code {string}")
    public void failedWith(int status, String errorCode) {
        assertThat(lastResponse.statusCode()).as("status of %s", lastResponse.body()).isEqualTo(status);
        assertThat(lastResponse.body()).contains(errorCode);
    }

    @Then("the stream ends with the error {string} and is not reported as complete")
    public void theStreamEndsWithTheError(String errorCode) {
        assertThat(lastResponse.statusCode()).isEqualTo(200);
        assertThat(lastResponse.body()).contains("Mock ", "event:error", errorCode).doesNotContain("[DONE]");
    }
}
