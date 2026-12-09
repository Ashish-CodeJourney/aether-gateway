package com.aether.gateway.acceptance.steps;

import com.aether.gateway.acceptance.support.AcceptanceEnvironment;
import com.aether.gateway.acceptance.support.GatewayClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class ProviderCredentialSteps {

    private final GatewayClient client = new GatewayClient();
    private HttpResponse<String> response;

    private static String url(String suffix) {
        return AcceptanceEnvironment.gatewayBaseUrl() + "/admin/provider-credentials" + suffix;
    }

    private static Map<String, String> admin() {
        return Map.of("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey());
    }

    @When("an operator stores provider credential {string} with secret {string}")
    @Given("an operator has stored provider credential {string} with secret {string}")
    public void anOperatorStoresACredential(String name, String secret) throws Exception {
        response = client.postJson(url(""), "{\"name\":\"" + name + "\",\"secret\":\"" + secret + "\"}", null, admin());
        assertThat(response.statusCode()).isEqualTo(201);
    }

    @When("an operator lists provider credentials")
    public void anOperatorListsCredentials() throws Exception {
        response = client.get(url(""), admin());
    }

    @When("an operator rotates provider credential {string} to {string}")
    public void anOperatorRotatesACredential(String name, String secret) throws Exception {
        response = client.putJson(url("/" + name), "{\"secret\":\"" + secret + "\"}", admin());
    }

    @When("an operator deletes provider credential {string}")
    public void anOperatorDeletesACredential(String name) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url("/" + name)))
                .timeout(Duration.ofSeconds(10))
                .header("X-Aether-Admin-Key", AcceptanceEnvironment.adminApiKey())
                .DELETE()
                .build();
        response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Then("the credential response has status {int} and does not contain {string}")
    public void theResponseHasStatusAndNoSecret(int status, String secret) {
        assertThat(response.statusCode()).isEqualTo(status);
        assertThat(response.body()).doesNotContain(secret);
    }

    @Then("the credential response lists {string}")
    public void theResponseLists(String name) {
        assertThat(response.body()).contains("\"name\":\"" + name + "\"");
    }

    private AcceptanceEnvironment.CreatedKey teamKey;

    @Given("an API key for team C")
    public void anApiKeyForTeamC() {
        teamKey = AcceptanceEnvironment.createApiKeyWithId(null, null, null);
    }

    @When("an operator maps team C's key to provider credential {string} for provider {string}")
    public void anOperatorMapsTheKey(String credential, String provider) {
        response = AcceptanceEnvironment.adminPut("/admin/api-keys/" + teamKey.id() + "/provider-credentials",
                "{\"providers\":{\"" + provider + "\":\"" + credential + "\"}}");
    }
}
