package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.IpAllowlist;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.IpAllowlistStorePort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class IpAllowlistAdminControllerTest {

    private static final UUID KEY = UUID.fromString("6a2f4c1e-0000-4000-8000-000000000116");

    private static final class FakeStore implements IpAllowlistStorePort {
        private final Map<String, IpAllowlist> stored = new HashMap<>();

        @Override
        public IpAllowlist find(String keyId) {
            return stored.getOrDefault(keyId, IpAllowlist.NONE);
        }

        @Override
        public void save(String keyId, IpAllowlist allowlist) {
            stored.put(keyId, allowlist);
        }
    }

    private final FakeStore store = new FakeStore();

    private WebTestClient client() {
        ApiKeyAdminPort keys = mock(ApiKeyAdminPort.class);
        when(keys.list()).thenReturn(List.of(new ApiKeySummary(KEY.toString(), "agent", "aeth_abc", List.of(), null, null, null, null, true,
                Instant.parse("2026-12-01T00:00:00Z"))));
        return WebTestClient.bindToController(new IpAllowlistAdminController(store, keys, Schedulers.immediate())).build();
    }

    @Test
    void anOperatorSetsAndReadsAKeysAllowlist() {
        WebTestClient client = client();

        client.put().uri("/admin/api-keys/{id}/ip-allowlist", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("allowedIps", List.of("10.0.0.0/8", "203.0.113.9")))
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.allowedIps[1]").isEqualTo("203.0.113.9");

        assertThat(store.find(KEY.toString())).isEqualTo(IpAllowlist.of(List.of("10.0.0.0/8", "203.0.113.9")));
        client.get().uri("/admin/api-keys/{id}/ip-allowlist", KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.allowedIps[0]").isEqualTo("10.0.0.0/8");
    }

    @Test
    void aKeyWithNoAllowlistReadsAsAnEmptyList() {
        client().get().uri("/admin/api-keys/{id}/ip-allowlist", KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.allowedIps.length()").isEqualTo(0);
    }

    @Test
    void anUnknownKeyIsNotFound() {
        UUID unknown = UUID.randomUUID();

        client().put().uri("/admin/api-keys/{id}/ip-allowlist", unknown)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("allowedIps", List.of("10.0.0.0/8")))
                .exchange()
                .expectStatus().isNotFound();
        client().get().uri("/admin/api-keys/{id}/ip-allowlist", unknown).exchange().expectStatus().isNotFound();
    }

    @Test
    void anInvalidEntryIsRejectedAndNothingIsStored() {
        client().put().uri("/admin/api-keys/{id}/ip-allowlist", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("allowedIps", List.of("10.0.0.0/8", "office.example.com")))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").value(detail -> assertThat(detail.toString()).contains("office.example.com"));

        assertThat(store.find(KEY.toString())).isEqualTo(IpAllowlist.NONE);
    }
}
