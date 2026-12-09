package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.credentials.CredentialCipher;
import com.aether.gateway.core.domain.credentials.MasterKey;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import com.aether.gateway.core.domain.credentials.StoredProviderCredential;
import com.aether.gateway.core.port.ProviderCredentialStorePort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.time.InstantSource;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderCredentialsAdminControllerTest {

    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");
    private static final String SECRET = "sk-live-do-not-echo-0123456789";

    private static final class MapStore implements ProviderCredentialStorePort {
        private final Map<String, StoredProviderCredential> rows = new ConcurrentHashMap<>();

        @Override
        public boolean create(StoredProviderCredential credential) {
            return rows.putIfAbsent(credential.name(), credential) == null;
        }

        @Override
        public boolean replace(StoredProviderCredential credential) {
            return rows.computeIfPresent(credential.name(), (name, old) -> credential) != null;
        }

        @Override
        public Optional<StoredProviderCredential> find(String name) {
            return Optional.ofNullable(rows.get(name));
        }

        @Override
        public List<StoredProviderCredential> list() {
            return rows.values().stream().sorted(Comparator.comparing(StoredProviderCredential::name)).toList();
        }

        @Override
        public boolean delete(String name) {
            return rows.remove(name) != null;
        }
    }

    private record Fixture(ProviderCredentialVault vault, WebTestClient client) {
    }

    private static Fixture fixture(boolean withMasterKey) {
        Optional<CredentialCipher> cipher = withMasterKey
                ? Optional.of(new CredentialCipher(MasterKey.fromBase64("k1", Base64.getEncoder().encodeToString(new byte[32])), List.of()))
                : Optional.empty();
        var vault = new ProviderCredentialVault(new MapStore(), cipher, InstantSource.fixed(NOW));
        var controller = new ProviderCredentialsAdminController(vault, Schedulers.immediate());
        return new Fixture(vault, WebTestClient.bindToController(controller).build());
    }

    private static WebTestClient.ResponseSpec create(WebTestClient client, String name, String secret) {
        return client.post().uri("/admin/provider-credentials").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("name", name, "secret", secret)).exchange();
    }

    @Test
    void creatingReturnsMetadataButNeverTheSecret() {
        Fixture f = fixture(true);

        String body = create(f.client(), "team-a-openai", SECRET).expectStatus().isCreated()
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("\"name\":\"team-a-openai\"").contains("\"keyId\":\"k1\"").doesNotContain(SECRET);
        assertThat(f.vault().reveal("team-a-openai")).contains(SECRET);
    }

    @Test
    void creatingADuplicateNameIsAConflict() {
        Fixture f = fixture(true);
        create(f.client(), "team-a-openai", SECRET);

        create(f.client(), "team-a-openai", "other").expectStatus().isEqualTo(409);
    }

    @Test
    void anInvalidNameOrBlankSecretIsABadRequest() {
        Fixture f = fixture(true);

        create(f.client(), "has space", SECRET).expectStatus().isBadRequest();
        create(f.client(), "ok", " ").expectStatus().isBadRequest();
    }

    @Test
    void listingNeverRevealsSecrets() {
        Fixture f = fixture(true);
        create(f.client(), "team-a-openai", SECRET);

        String body = f.client().get().uri("/admin/provider-credentials").exchange()
                .expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("team-a-openai").doesNotContain(SECRET);
    }

    @Test
    void rotatingReplacesTheSecret() {
        Fixture f = fixture(true);
        create(f.client(), "team-a-openai", SECRET);

        String body = f.client().put().uri("/admin/provider-credentials/team-a-openai").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("secret", "sk-rotated")).exchange()
                .expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).doesNotContain("sk-rotated");
        assertThat(f.vault().reveal("team-a-openai")).contains("sk-rotated");
    }

    @Test
    void rotatingAnUnknownCredentialIsNotFound() {
        fixture(true).client().put().uri("/admin/provider-credentials/nope").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("secret", "x")).exchange().expectStatus().isNotFound();
    }

    @Test
    void deletingRemovesTheCredential() {
        Fixture f = fixture(true);
        create(f.client(), "team-a-openai", SECRET);

        f.client().delete().uri("/admin/provider-credentials/team-a-openai").exchange().expectStatus().isNoContent();
        f.client().delete().uri("/admin/provider-credentials/team-a-openai").exchange().expectStatus().isNotFound();
    }

    @Test
    void reEncryptReportsHowManyRowsMoved() {
        Fixture f = fixture(true);
        create(f.client(), "team-a-openai", SECRET);

        f.client().post().uri("/admin/provider-credentials/re-encrypt").exchange()
                .expectStatus().isOk().expectBody().jsonPath("$.reEncrypted").isEqualTo(0);
    }

    @Test
    void withoutAMasterKeyWritesAreUnavailable() {
        Fixture f = fixture(false);

        String body = create(f.client(), "team-a-openai", SECRET).expectStatus().isEqualTo(503)
                .expectBody(String.class).returnResult().getResponseBody();

        assertThat(body).contains("AETHER_CREDENTIALS_MASTER_KEY").doesNotContain(SECRET);
    }
}
