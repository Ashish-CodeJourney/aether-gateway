package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.After;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class PolicyRulesSteps {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final GatewayClient client = new GatewayClient();
    private boolean policiesChanged;
    private String rawKey;
    private HttpResponse<String> response;
    private HttpResponse<String> reloadResponse;

    @Given("the policy file allows keys tagged {string} only the {string} route")
    public void thePolicyFileAllowsKeysTaggedOnlyTheRoute(String tag, String route) throws Exception {
        policiesChanged = true;
        Files.writeString(AcceptanceEnvironment.policiesConfigPath(), """
                mode: enforce
                rules:
                  - id: research-routes
                    match:
                      keyTags: ["%s"]
                      routeAliasNotIn: ["%s"]
                    action: deny
                    reason: research keys may only use the research routes
                """.formatted(tag, route));
    }

    @Given("the policy file keeps keys tagged {string} on providers in region {string} where only {string} is in {string}")
    public void thePolicyFileKeepsKeysInARegion(String tag, String region, String provider, String providerRegion) throws Exception {
        policiesChanged = true;
        Files.writeString(AcceptanceEnvironment.policiesConfigPath(), """
                providerRegions:
                  %s: %s
                rules:
                  - id: eu-residency
                    match:
                      keyTags: ["%s"]
                      regionNotIn: ["%s"]
                    action: deny
                    reason: keys tagged for the region must stay on its providers
                """.formatted(provider, providerRegion, tag, region));
    }

    @Given("the policy file forces max_tokens to {int} for keys tagged {string}")
    public void thePolicyFileForcesMaxTokens(int maxTokens, String tag) throws Exception {
        policiesChanged = true;
        Files.writeString(AcceptanceEnvironment.policiesConfigPath(), """
                rules:
                  - id: cap-tokens
                    match:
                      keyTags: ["%s"]
                    action: force
                    set:
                      max_tokens: %d
                """.formatted(tag, maxTokens));
    }

    @Then("the response names forced rule {string}")
    public void theResponseNamesForcedRule(String ruleId) {
        assertThat(response.headers().firstValue("X-Aether-Policy-Forced")).contains(ruleId);
    }

    @Then("the admin policy listing shows rule {string} with action {string}")
    public void theAdminPolicyListingShowsRule(String ruleId, String action) throws Exception {
        HttpResponse<String> listing = client.get(AcceptanceEnvironment.gatewayBaseUrl() + "/admin/policies",
                Map.of("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey()));
        assertThat(listing.statusCode()).as(listing.body()).isEqualTo(200);
        var rule = JSON.readTree(listing.body()).get("rules").get(0);
        assertThat(rule.get("id").asText()).isEqualTo(ruleId);
        assertThat(rule.get("action").asText()).isEqualTo(action);
    }

    @Given("the policies are reloaded")
    public void thePoliciesAreReloaded() throws Exception {
        reloadResponse = reload();
        assertThat(reloadResponse.statusCode()).as(reloadResponse.body()).isEqualTo(200);
    }

    @When("the policy file is replaced with an invalid one and reloaded")
    public void thePolicyFileIsReplacedWithAnInvalidOneAndReloaded() throws Exception {
        Files.writeString(AcceptanceEnvironment.policiesConfigPath(), """
                rules:
                  - id: broken
                    action: block
                    reason: not a real action
                """);
        reloadResponse = reload();
    }

    @Then("the reload is rejected with status {int}")
    public void theReloadIsRejectedWithStatus(int status) {
        assertThat(reloadResponse.statusCode()).isEqualTo(status);
    }

    @Given("an API key tagged {string}")
    public void anApiKeyTagged(String tag) {
        rawKey = AcceptanceEnvironment.createTaggedApiKey(List.of(tag));
    }

    @When("that key requests the {string} route")
    public void thatKeyRequestsTheRoute(String route) throws Exception {
        Map<String, Object> body = Map.of("model", route, "messages", List.of(Map.of("role", "user", "content", "hello")));
        response = client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/v1/chat/completions",
                JSON.writeValueAsString(body), rawKey, Map.of("X-Aether-No-Cache", "true"));
    }

    @Then("the policy response status is {int}")
    public void thePolicyResponseStatusIs(int status) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    }

    @Then("the policy response names rule {string}")
    public void thePolicyResponseNamesRule(String ruleId) {
        assertThat(JSON.readTree(response.body()).get("title").asText()).isEqualTo("policy_denied");
        assertThat(response.body()).contains(ruleId);
        assertThat(response.headers().firstValue("X-Aether-Policy-Rule")).contains(ruleId);
    }

    @After
    public void clearThePolicies() throws Exception {
        if (policiesChanged) {
            Files.writeString(AcceptanceEnvironment.policiesConfigPath(), "rules: []\n");
            reload();
        }
    }

    private HttpResponse<String> reload() throws Exception {
        return client.postJson(AcceptanceEnvironment.gatewayBaseUrl() + "/admin/policies/reload", "", null,
                Map.of("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey()));
    }
}
