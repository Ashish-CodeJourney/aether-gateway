package com.aether.gateway.providers.azure;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AzureCredentialsTest {

    private static final AzureAuthSettings CLIENT_SECRET =
            new AzureAuthSettings(AzureAuthSettings.CLIENT_SECRET, "AZURE_TENANT_ID", "AZURE_CLIENT_ID", "AZURE_CLIENT_SECRET");
    private static final AzureAuthSettings MANAGED_IDENTITY =
            new AzureAuthSettings(AzureAuthSettings.MANAGED_IDENTITY, "AZURE_TENANT_ID", "AZURE_CLIENT_ID", "AZURE_CLIENT_SECRET");
    private static final AzureAuthSettings API_KEY =
            new AzureAuthSettings(AzureAuthSettings.API_KEY, "AZURE_TENANT_ID", "AZURE_CLIENT_ID", "AZURE_CLIENT_SECRET");

    private final List<String> validatedUrls = new ArrayList<>();

    private AzureCredential resolve(AzureAuthSettings auth, String apiKey, Map<String, String> env) {
        return AzureCredentials.resolve(auth, apiKey, env, validatedUrls::add, Clock.systemUTC(), RestClient.builder());
    }

    private static HttpHeaders authorise(AzureCredential credential) {
        HttpHeaders headers = new HttpHeaders();
        credential.authorize(headers);
        return headers;
    }

    @Test
    void apiKeyModeSendsTheKeyInTheApiKeyHeader() {
        assertThat(authorise(resolve(API_KEY, "k1", Map.of())).getFirst("api-key")).isEqualTo("k1");
    }

    @Test
    void aSuppliedKeyWinsOverEntraAuthSoBringYourOwnKeyWorks() {
        assertThat(authorise(resolve(MANAGED_IDENTITY, "byok", Map.of())).getFirst("api-key")).isEqualTo("byok");
    }

    @Test
    void clientSecretModeChecksTheTokenUrlAgainstTheSsrfRulesAndTheMicrosoftAuthorityHosts() {
        resolve(CLIENT_SECRET, null, Map.of("AZURE_TENANT_ID", "contoso.onmicrosoft.com", "AZURE_CLIENT_ID", "c", "AZURE_CLIENT_SECRET", "s"));

        assertThat(validatedUrls).containsExactly("https://login.microsoftonline.com/contoso.onmicrosoft.com/oauth2/v2.0/token");
    }

    @Test
    void anAuthorityHostOutsideTheTrustedListIsRefused() {
        Map<String, String> env = Map.of("AZURE_TENANT_ID", "t", "AZURE_CLIENT_ID", "c", "AZURE_CLIENT_SECRET", "s",
                "AZURE_AUTHORITY_HOST", "https://login.attacker.example");

        assertThatThrownBy(() -> resolve(CLIENT_SECRET, null, env))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(AzureCredentials.TOKEN_HOSTS_SETTING);
    }

    @Test
    void anOperatorCanTrustAnExtraAuthorityHost() {
        Map<String, String> env = Map.of("AZURE_TENANT_ID", "t", "AZURE_CLIENT_ID", "c", "AZURE_CLIENT_SECRET", "s",
                "AZURE_AUTHORITY_HOST", "https://login.sovereign.example/", AzureCredentials.TOKEN_HOSTS_SETTING, "login.sovereign.example");

        resolve(CLIENT_SECRET, null, env);

        assertThat(validatedUrls).containsExactly("https://login.sovereign.example/t/oauth2/v2.0/token");
    }

    @Test
    void aPlainHttpAuthorityIsRefused() {
        Map<String, String> env = Map.of("AZURE_TENANT_ID", "t", "AZURE_CLIENT_ID", "c", "AZURE_CLIENT_SECRET", "s",
                "AZURE_AUTHORITY_HOST", "http://login.microsoftonline.com");

        assertThatThrownBy(() -> resolve(CLIENT_SECRET, null, env)).hasMessageContaining("https");
    }

    @Test
    void aTenantThatIsNotAPlainIdentifierIsRefused() {
        Map<String, String> env = Map.of("AZURE_TENANT_ID", "../evil", "AZURE_CLIENT_ID", "c", "AZURE_CLIENT_SECRET", "s");

        assertThatThrownBy(() -> resolve(CLIENT_SECRET, null, env)).hasMessageContaining("AZURE_TENANT_ID");
    }

    @Test
    void missingClientSecretSettingsFailEachRequestNamingTheVariable() {
        AzureCredential credential = resolve(CLIENT_SECRET, null, Map.of("AZURE_TENANT_ID", "t"));

        assertThatThrownBy(() -> authorise(credential)).hasMessageContaining("AZURE_CLIENT_ID").hasMessageContaining("AZURE_CLIENT_SECRET");
    }

    @Test
    void managedIdentityUsesThePlatformIdentityEndpointWhenOneIsSet() throws IOException, InterruptedException {
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setHeader("Content-Type", "application/json")
                    .setBody("{\"access_token\":\"mi-token\",\"expires_on\":\"4102444800\"}"));
            server.start();
            Map<String, String> env = Map.of("IDENTITY_ENDPOINT", server.url("/msi/token").toString(), "IDENTITY_HEADER", "h",
                    "AZURE_CLIENT_ID", "user-assigned");

            HttpHeaders headers = authorise(resolve(MANAGED_IDENTITY, null, env));

            assertThat(headers.getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer mi-token");
            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getHeader("X-IDENTITY-HEADER")).isEqualTo("h");
            assertThat(request.getPath()).contains("client_id=user-assigned");
        }
    }
}
