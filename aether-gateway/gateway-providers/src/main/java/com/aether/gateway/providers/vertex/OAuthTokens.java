package com.aether.gateway.providers.vertex;

import com.aether.gateway.providers.cloudauth.Expiring;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.time.Instant;

final class OAuthTokens {

    static final String CLOUD_PLATFORM_SCOPE = "https://www.googleapis.com/auth/cloud-platform";

    private OAuthTokens() {
    }

    static Expiring<String> postForm(RestClient restClient, String tokenUrl, MultiValueMap<String, String> form, Instant now) {
        JsonNode response = restClient.post()
                .uri(URI.create(tokenUrl))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(JsonNode.class);
        return fromOAuthResponse(response, now);
    }

    static Expiring<String> fromOAuthResponse(JsonNode response, Instant now) {
        long expiresIn = response.path("expires_in").asLong(0);
        return new Expiring<>(response.path("access_token").asString(), now.plusSeconds(expiresIn));
    }
}
