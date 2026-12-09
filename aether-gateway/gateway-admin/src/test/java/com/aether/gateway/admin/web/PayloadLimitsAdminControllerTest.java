package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.PayloadLimitsStorePort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PayloadLimitsAdminControllerTest {

    private static final UUID KEY = UUID.fromString("6a2f4c1e-0000-4000-8000-000000000035");

    private static final class FakeStore implements PayloadLimitsStorePort {
        private final Map<String, PayloadLimits> stored = new HashMap<>();

        @Override
        public Optional<PayloadLimits> find(String keyId) {
            return Optional.ofNullable(stored.get(keyId));
        }

        @Override
        public void save(String keyId, PayloadLimits limits) {
            stored.put(keyId, limits);
        }
    }

    private final FakeStore store = new FakeStore();

    private WebTestClient client() {
        ApiKeyAdminPort keys = mock(ApiKeyAdminPort.class);
        when(keys.list()).thenReturn(List.of(new ApiKeySummary(KEY.toString(), "agent", "aeth_abc", List.of(), null, null, null, null, true,
                Instant.parse("2026-12-01T00:00:00Z"))));
        return WebTestClient.bindToController(new PayloadLimitsAdminController(store, keys, Schedulers.immediate())).build();
    }

    @Test
    void anOperatorSetsAndReadsAKeysPayloadLimits() {
        WebTestClient client = client();

        client.put().uri("/admin/api-keys/{id}/payload-limits", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("maxToolResultBytes", 65536, "maxMessages", 60, "action", "trim", "keepRecentTurns", 3,
                        "maxImageBytes", 2_000_000))
                .exchange()
                .expectStatus().isOk();

        assertThat(store.find(KEY.toString())).contains(new PayloadLimits(65536, 60, PayloadLimits.OverLimitAction.TRIM, 3, 2_000_000L));
        client.get().uri("/admin/api-keys/{id}/payload-limits", KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.maxToolResultBytes").isEqualTo(65536)
                .jsonPath("$.action").isEqualTo("trim")
                .jsonPath("$.keepRecentTurns").isEqualTo(3)
                .jsonPath("$.maxImageBytes").isEqualTo(2_000_000);
    }

    @Test
    void aKeyWithoutStoredLimitsReadsAsNotFound() {
        client().get().uri("/admin/api-keys/{id}/payload-limits", KEY).exchange().expectStatus().isNotFound();
    }

    @Test
    void anUnknownKeyIsNotFound() {
        UUID unknown = UUID.randomUUID();

        client().put().uri("/admin/api-keys/{id}/payload-limits", unknown)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("maxMessages", 5))
                .exchange()
                .expectStatus().isNotFound();

        assertThat(store.find(unknown.toString())).isEmpty();
    }

    @Test
    void invalidLimitsAreRejected() {
        WebTestClient client = client();

        client.put().uri("/admin/api-keys/{id}/payload-limits", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("maxToolResultBytes", -1))
                .exchange()
                .expectStatus().isBadRequest();
        client.put().uri("/admin/api-keys/{id}/payload-limits", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("action", "shrink"))
                .exchange()
                .expectStatus().isBadRequest();

        assertThat(store.find(KEY.toString())).isEmpty();
    }
}
