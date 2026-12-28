package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.http.HttpResponse;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class RequestParameterSteps {

    private static final String IGNORED_HEADER = "X-Aether-Ignored-Parameters";

    private final GatewayClient client = new GatewayClient();
    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpResponse<String> response;

    private void ask(String fields, Map<String, String> headers) throws Exception {
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                "{\"model\":\"mock\",\"messages\":[{\"role\":\"user\",\"content\":\"list the parameters you received\"}]," + fields + "}",
                AcceptanceEnvironment.createApiKey(null, null, null), headers);
    }

    private String reply() {
        return body().at("/choices/0/message/content").asString();
    }

    private JsonNode body() {
        return objectMapper.readTree(response.body());
    }

    @When("^a client asks which parameters the provider received, sending (.+)$")
    public void aClientAsksWhichParametersTheProviderReceived(String fields) throws Exception {
        ask(fields, Map.of());
    }

    @When("^a client with strict parameters asks which parameters the provider received, sending (.+)$")
    public void aClientWithStrictParametersAsks(String fields) throws Exception {
        ask(fields, Map.of("X-Aether-Strict-Parameters", "true"));
    }

    @Then("the parameters response status is {int}")
    public void theParametersResponseStatusIs(int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    }

    @Then("^the provider received \"(.+)\"$")
    public void theProviderReceived(String parameter) {
        assertThat(reply()).contains(parameter);
    }

    @Then("^the provider did not receive \"(.+)\"$")
    public void theProviderDidNotReceive(String parameter) {
        assertThat(reply()).startsWith("Mock received").doesNotContain(parameter);
    }

    @Then("no parameter is reported as ignored")
    public void noParameterIsReportedAsIgnored() {
        assertThat(response.headers().firstValue(IGNORED_HEADER)).isEmpty();
    }

    @Then("the parameters reported as ignored are {string}")
    public void theParametersReportedAsIgnoredAre(String names) {
        assertThat(response.headers().firstValue(IGNORED_HEADER)).hasValue(names);
    }

    @Then("the parameters error is {string} naming {string}")
    public void theParametersErrorIs(String code, String name) {
        assertThat(body().path("title").asString()).isEqualTo(code);
        assertThat(body().path("detail").asString()).contains(name);
    }

    @Then("the parameters error has the problem fields and no OpenAI \"error\" object")
    public void theParametersErrorHasTheProblemFields() {
        assertThat(body().propertyNames()).containsExactlyInAnyOrder("type", "title", "status", "detail", "instance");
        assertThat(body().path("instance").asString()).isEqualTo("/v1/chat/completions");
    }
}
