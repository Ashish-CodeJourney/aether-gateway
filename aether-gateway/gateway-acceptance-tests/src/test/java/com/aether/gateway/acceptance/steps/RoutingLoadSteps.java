package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What an operator sees when the routing file they reload is wrong:
 * the reload is refused with the reason, over the real
 * {@code POST /admin/routes/reload}, and the routes loaded before keep
 * serving.
 */
public class RoutingLoadSteps {

    private final GatewayClient client = new GatewayClient();
    private String originalRoutingYaml;
    private HttpResponse<String> reloadResponse;

    @Given("an operator adds a {string} provider named {string} with settings {string}")
    public void anOperatorAddsAProviderNamedWithSettings(String type, String name, String settings) throws Exception {
        String settingLines = Arrays.stream(settings.split(","))
                .filter(setting -> !setting.isBlank())
                .map(setting -> "\n    " + setting.replaceFirst("=", ": "))
                .collect(Collectors.joining());
        rewriteRouting("(?m)^providers:$", "providers:\n  " + name + ":\n    type: " + type + settingLines);
    }

    @Given("an operator adds a provider named {string} with no type and no base URL")
    public void anOperatorAddsAProviderNamedWithNoTypeAndNoBaseUrl(String name) throws Exception {
        rewriteRouting("(?m)^providers:$", "providers:\n  " + name + ":\n    apiKeyEnvVar: SOME_KEY");
    }

    @Given("an operator adds a route {string} whose chain member names no model")
    public void anOperatorAddsARouteWhoseChainMemberNamesNoModel(String alias) throws Exception {
        rewriteRouting("(?m)^routes:$", "routes:\n  - alias: " + alias + "\n    chain:\n      - provider: echo");
    }

    @When("the operator reloads the routing policy")
    public void theOperatorReloadsTheRoutingPolicy() {
        reloadResponse = AcceptanceEnvironment.adminPost("/admin/routes/reload", "");
    }

    @Then("the reload is rejected as a bad request")
    public void theReloadIsRejectedAsABadRequest() {
        assertThat(reloadResponse.statusCode()).as(reloadResponse.body()).isEqualTo(400);
    }

    @Then("the rejection says {string}")
    public void theRejectionSays(String reason) {
        assertThat(reloadResponse.body()).contains(reason);
    }

    @Then("a chat completion through the {string} route is still served")
    public void aChatCompletionThroughTheRouteIsStillServed(String model) throws Exception {
        String body = "{\"model\": \"" + model + "\", \"messages\": [{\"role\": \"user\", \"content\": \"still serving?\"}]}";
        HttpResponse<String> response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    }

    @After
    public void restoreTheOriginalRoutingConfig() throws Exception {
        if (originalRoutingYaml != null) {
            Files.writeString(AcceptanceEnvironment.routingConfigPath(), originalRoutingYaml);
            AcceptanceEnvironment.adminPost("/admin/routes/reload", "");
        }
    }

    private void rewriteRouting(String anchor, String replacement) throws Exception {
        Path path = AcceptanceEnvironment.routingConfigPath();
        originalRoutingYaml = Files.readString(path);
        Files.writeString(path, originalRoutingYaml.replaceFirst(anchor, replacement));
    }
}
