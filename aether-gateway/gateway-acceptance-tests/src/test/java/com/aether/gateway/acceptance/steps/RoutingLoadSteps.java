package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What an operator sees when the routing file they reload is wrong:
 * the reload is refused with the reason, over the real
 * {@code POST /admin/routes/reload}, and the routes loaded before keep
 * serving. And what they see when it loads but a provider in it has no
 * credentials (issue #198): the provider is passed over and provider
 * health says why.
 */
public class RoutingLoadSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayClient client = new GatewayClient();
    private String originalRoutingYaml;
    private HttpResponse<String> reloadResponse;
    private HttpResponse<String> chatResponse;
    private AcceptanceEnvironment.SecondGateway secondGateway;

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

    @Given("an operator adds an {string} provider named {string} whose key variable {string} is not set")
    public void anOperatorAddsAProviderWhoseKeyVariableIsNotSet(String type, String name, String variable) throws Exception {
        assertThat(System.getenv(variable)).as("the gateway inherits this environment, so %s must be unset", variable).isNull();
        rewriteRouting("(?m)^providers:$", "providers:\n  " + name + ":\n    type: " + type
                + "\n    baseUrl: " + AcceptanceEnvironment.mockPrimaryBaseUrl() + "\n    apiKeyEnvVar: " + variable);
    }

    @Given("an operator adds a route {string} that tries {string} before {string}")
    public void anOperatorAddsARouteThatTriesOneProviderBeforeAnother(String alias, String first, String second) throws Exception {
        rewriteRouting("(?m)^routes:$", "routes:\n  - alias: " + alias + "\n    chain:\n      - { provider: " + first
                + ", model: mock }\n      - { provider: " + second + ", model: mock }");
    }

    @Given("an operator adds a route {string} that tries only {string}")
    public void anOperatorAddsARouteThatTriesOnly(String alias, String provider) throws Exception {
        rewriteRouting("(?m)^routes:$", "routes:\n  - alias: " + alias + "\n    chain:\n      - { provider: " + provider + ", model: mock }");
    }

    @Then("the reload is accepted")
    public void theReloadIsAccepted() {
        assertThat(reloadResponse.statusCode()).as(reloadResponse.body()).isEqualTo(200);
    }

    @Then("a chat completion through the {string} route is served by {string} after passing over {string}")
    public void aChatCompletionIsServedByAfterPassingOver(String model, String servedBy, String passedOver) throws Exception {
        HttpResponse<String> response = chat(model);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-Aether-Provider")).contains(servedBy);
        assertThat(response.headers().firstValue("X-Aether-Failover-Chain").orElse("")).contains(passedOver).contains(servedBy);
    }

    @Then("a chat completion through the {string} route is served by {string}")
    public void aChatCompletionIsServedBy(String model, String servedBy) throws Exception {
        HttpResponse<String> response = chat(model);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-Aether-Provider")).contains(servedBy);
    }

    @Then("the rejection does not give away the admin key")
    public void theRejectionDoesNotGiveAwayTheAdminKey() {
        assertThat(reloadResponse.body()).doesNotContain(AcceptanceEnvironment.adminApiKey());
    }

    @Then("a chat completion through the {string} route is refused with status {int} and code {string}")
    public void aChatCompletionIsRefusedWith(String model, int status, String code) throws Exception {
        chatResponse = chat(model);
        assertThat(chatResponse.statusCode()).as(chatResponse.body()).isEqualTo(status);
        assertThat(chatResponse.body()).contains(code);
    }

    @Then("the refusal does not name {string}")
    public void theRefusalDoesNotName(String variable) {
        assertThat(chatResponse.body()).doesNotContain(variable);
    }

    @Then("provider health shows {string} with missing credentials, naming {string}")
    public void providerHealthShowsMissingCredentials(String provider, String variable) throws Exception {
        assertThat(healthOf(provider)).isNotEmpty().allSatisfy(entry -> {
            assertThat(entry.get("credentials")).isEqualTo("missing");
            assertThat((String) entry.get("credentials_detail")).contains(variable);
        });
    }

    @Then("provider health shows {string} with credentials")
    public void providerHealthShowsCredentials(String provider) throws Exception {
        assertThat(healthOf(provider)).isNotEmpty().allSatisfy(entry -> {
            assertThat(entry.get("credentials")).isEqualTo("ok");
            assertThat(entry).doesNotContainKey("credentials_detail");
        });
    }

    private static List<Map<String, Object>> healthOf(String provider) throws Exception {
        HttpResponse<String> health = AcceptanceEnvironment.adminGet("/admin/providers/health");
        assertThat(health.statusCode()).as(health.body()).isEqualTo(200);
        List<Map<String, Object>> entries = JSON.readValue(health.body(), new TypeReference<>() { });
        return entries.stream().filter(entry -> provider.equals(entry.get("provider"))).toList();
    }

    private HttpResponse<String> chat(String model) throws Exception {
        String body = "{\"model\": \"" + model + "\", \"messages\": [{\"role\": \"user\", \"content\": \"who answers?\"}]}";
        return client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions", body);
    }

    @Given("a second gateway is started with a provider {string} on the host {string} before an in-process {string} provider")
    public void aSecondGatewayIsStartedWithAProviderOnAHostThatDoesNotResolve(String provider, String host, String fallback)
            throws Exception {
        secondGateway = AcceptanceEnvironment.startSecondGateway("""
                providers:
                  %s:
                    type: openai
                    baseUrl: https://%s/v1
                  %s:
                    type: echo
                routes:
                  - alias: chat
                    chain:
                      - { provider: %s, model: gpt-4o-mini }
                      - { provider: %s, model: echo-1 }
                """.formatted(provider, host, fallback, provider, fallback));
    }

    @Then("the second gateway is healthy")
    public void theSecondGatewayIsHealthy() throws Exception {
        assertThat(client.get(secondGateway.baseUrl() + "/healthz").statusCode()).isEqualTo(200);
    }

    @Then("its startup log warns that the host {string} of {string} could not be resolved")
    public void itsStartupLogWarnsThatTheHostCouldNotBeResolved(String host, String provider) {
        assertThat(secondGateway.output())
                .contains("WARN")
                .contains("Provider '" + provider + "' base URL host could not be resolved: " + host);
    }

    @Then("a chat completion through its {string} route is served by {string} after passing over {string}")
    public void aChatCompletionThroughItsRouteIsServedBy(String model, String servedBy, String passedOver) throws Exception {
        String body = "{\"model\": \"" + model + "\", \"messages\": [{\"role\": \"user\", \"content\": \"who answers?\"}]}";
        HttpResponse<String> response = client.postJson(secondGateway.baseUrl() + "/v1/chat/completions", body);
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.headers().firstValue("X-Aether-Provider")).contains(servedBy);
        assertThat(response.headers().firstValue("X-Aether-Failover-Chain").orElse("")).contains(passedOver).contains(servedBy);
    }

    @Then("its provider health shows {string} with an unverified address")
    public void itsProviderHealthShowsAnUnverifiedAddress(String provider) throws Exception {
        HttpResponse<String> health = secondGateway.adminGet("/admin/providers/health");
        assertThat(health.statusCode()).as(health.body()).isEqualTo(200);
        List<Map<String, Object>> entries = JSON.readValue(health.body(), new TypeReference<>() { });
        assertThat(entries.stream().filter(entry -> provider.equals(entry.get("provider")))).isNotEmpty().allSatisfy(entry -> {
            assertThat(entry.get("address")).isEqualTo("unverified");
            assertThat((String) entry.get("address_detail")).contains("could not be resolved");
        });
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
    public void stopTheSecondGateway() {
        if (secondGateway != null) {
            secondGateway.close();
        }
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
        String current = Files.readString(path);
        if (originalRoutingYaml == null) {
            originalRoutingYaml = current;
        }
        Files.writeString(path, current.replaceFirst(anchor, java.util.regex.Matcher.quoteReplacement(replacement)));
    }
}
