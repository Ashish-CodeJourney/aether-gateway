package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.credentials.ProviderCredentialSummary;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import com.aether.gateway.core.domain.credentials.ProviderKeyMappings;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.ProviderKeyMappingStorePort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProviderKeyMappingAdminControllerTest {

    private static final UUID KEY = UUID.fromString("6a2f4c1e-0000-4000-8000-000000000115");
    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");

    private static final class FakeStore implements ProviderKeyMappingStorePort {
        private final Map<String, Map<String, String>> stored = new HashMap<>();

        @Override
        public Map<String, String> find(String apiKeyId) {
            return stored.getOrDefault(apiKeyId, Map.of());
        }

        @Override
        public void save(String apiKeyId, Map<String, String> mapping) {
            stored.put(apiKeyId, Map.copyOf(mapping));
        }
    }

    private final FakeStore store = new FakeStore();

    private WebTestClient client() {
        ApiKeyAdminPort keys = mock(ApiKeyAdminPort.class);
        when(keys.list()).thenReturn(List.of(new ApiKeySummary(KEY.toString(), "team-a", "aeth_abc", List.of(), null, null, null, null, true,
                NOW)));
        ProviderCredentialVault vault = mock(ProviderCredentialVault.class);
        when(vault.list()).thenReturn(List.of(new ProviderCredentialSummary("team-a-openai", "k1", NOW, NOW)));
        return WebTestClient.bindToController(new ProviderKeyMappingAdminController(
                new ProviderKeyMappings(store, InstantSource.fixed(NOW), Duration.ZERO), vault, keys, Schedulers.immediate())).build();
    }

    @Test
    void anOperatorMapsAKeyToItsOwnStoredProviderCredential() {
        WebTestClient client = client();

        client.put().uri("/admin/api-keys/{id}/provider-credentials", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("providers", Map.of("openai-main", "team-a-openai")))
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.providers.openai-main").isEqualTo("team-a-openai");

        assertThat(store.find(KEY.toString())).containsExactlyEntriesOf(Map.of("openai-main", "team-a-openai"));
        client.get().uri("/admin/api-keys/{id}/provider-credentials", KEY).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.providers.openai-main").isEqualTo("team-a-openai");
    }

    @Test
    void aMappingToACredentialThatDoesNotExistIsRefused() {
        client().put().uri("/admin/api-keys/{id}/provider-credentials", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("providers", Map.of("openai-main", "nope")))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").value(detail -> assertThat((String) detail).contains("nope"));

        assertThat(store.find(KEY.toString())).isEmpty();
    }

    @Test
    void anUnknownKeyIs404AndAMalformedIdIs400() {
        WebTestClient client = client();

        client.get().uri("/admin/api-keys/{id}/provider-credentials", UUID.randomUUID()).exchange().expectStatus().isNotFound();
        client.get().uri("/admin/api-keys/not-a-uuid/provider-credentials").exchange().expectStatus().isBadRequest();
    }

    @Test
    void anEmptyMappingClearsIt() {
        store.save(KEY.toString(), Map.of("openai-main", "team-a-openai"));

        client().put().uri("/admin/api-keys/{id}/provider-credentials", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("providers", Map.of()))
                .exchange()
                .expectStatus().isOk();

        assertThat(store.find(KEY.toString())).isEmpty();
    }
}
