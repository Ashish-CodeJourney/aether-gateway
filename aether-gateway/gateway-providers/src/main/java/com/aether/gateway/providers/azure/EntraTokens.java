package com.aether.gateway.providers.azure;

import com.aether.gateway.providers.cloudauth.Expiring;
import com.aether.gateway.providers.cloudauth.RefreshingCache;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.function.Supplier;

/**
 * Microsoft Entra ID access tokens for Azure OpenAI, cached until shortly
 * before they expire (the same {@link RefreshingCache} the AWS and Google
 * credential sources use). Two sources: the OAuth 2.0 client-credentials
 * grant (tenant, client ID and secret), and managed identity, either the
 * VM/AKS instance metadata service or the App Service / Container Apps
 * identity endpoint.
 */
public final class EntraTokens {

    static final String SCOPE = "https://cognitiveservices.azure.com/.default";
    static final String RESOURCE = "https://cognitiveservices.azure.com";
    public static final String IMDS_TOKEN_URL = "http://169.254.169.254/metadata/identity/oauth2/token";

    private EntraTokens() {
    }

    public static Supplier<String> clientCredentials(String tokenUrl, String clientId, String clientSecret, Clock clock,
                                                     RestClient.Builder restBuilder) {
        RestClient restClient = restBuilder.build();
        return RefreshingCache.of(() -> {
            var form = new LinkedMultiValueMap<String, String>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", clientId);
            form.add("client_secret", clientSecret);
            form.add("scope", SCOPE);
            JsonNode response = restClient.post()
                    .uri(URI.create(tokenUrl))
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(JsonNode.class);
            return token(response, clock.instant());
        }, clock);
    }

    /**
     * {@code identityHeader} is App Service's {@code IDENTITY_HEADER}; when
     * it is set the endpoint is the platform's {@code IDENTITY_ENDPOINT},
     * otherwise the instance metadata service. {@code clientId} selects a
     * user-assigned identity and may be null for the system identity.
     */
    public static Supplier<String> managedIdentity(String endpoint, String identityHeader, String clientId, Clock clock,
                                                   RestClient.Builder restBuilder) {
        RestClient restClient = restBuilder.build();
        boolean appService = identityHeader != null && !identityHeader.isBlank();
        var uri = UriComponentsBuilder.fromUriString(endpoint)
                .queryParam("api-version", appService ? "2019-08-01" : "2018-02-01")
                .queryParam("resource", RESOURCE);
        if (clientId != null && !clientId.isBlank()) {
            uri.queryParam("client_id", clientId);
        }
        URI tokenUri = uri.encode().build().toUri();
        return RefreshingCache.of(() -> {
            JsonNode response = restClient.get()
                    .uri(tokenUri)
                    .headers(headers -> {
                        if (appService) {
                            headers.set("X-IDENTITY-HEADER", identityHeader);
                        } else {
                            headers.set("Metadata", "true");
                        }
                    })
                    .retrieve()
                    .body(JsonNode.class);
            return token(response, clock.instant());
        }, clock);
    }

    static Expiring<String> token(JsonNode response, Instant now) {
        String accessToken = response.path("access_token").asString(null);
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalStateException("Microsoft Entra ID token response has no access_token");
        }
        long expiresIn = seconds(response.path("expires_in"));
        if (expiresIn > 0) {
            return new Expiring<>(accessToken, now.plusSeconds(expiresIn));
        }
        long expiresOn = seconds(response.path("expires_on"));
        return new Expiring<>(accessToken, expiresOn > 0 ? Instant.ofEpochSecond(expiresOn) : now);
    }

    private static long seconds(JsonNode node) {
        if (node.isNumber()) {
            return node.asLong();
        }
        try {
            return node.isString() ? Long.parseLong(node.asString().strip()) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
