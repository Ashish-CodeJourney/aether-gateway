package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.CustomerBudgetStorePort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CustomerBudgetAdminControllerTest {

    private static final UUID KEY = UUID.fromString("6a2f4c1e-0000-4000-8000-000000000109");

    private static final class FakeStore implements CustomerBudgetStorePort {
        private final Map<String, CustomerBudgets> stored = new HashMap<>();

        @Override
        public CustomerBudgets find(String keyId) {
            return stored.getOrDefault(keyId, CustomerBudgets.NONE);
        }

        @Override
        public void save(String keyId, CustomerBudgets budgets) {
            stored.put(keyId, budgets);
        }
    }

    private final FakeStore store = new FakeStore();

    private WebTestClient client() {
        ApiKeyAdminPort keys = mock(ApiKeyAdminPort.class);
        when(keys.list()).thenReturn(List.of(new ApiKeySummary(KEY.toString(), "saas", "aeth_abc", List.of(), null, null, null, null, true,
                Instant.parse("2026-12-01T00:00:00Z"))));
        return WebTestClient.bindToController(new CustomerBudgetAdminController(store, keys, Schedulers.immediate())).build();
    }

    @Test
    void anOperatorSetsAndReadsAKeysCustomerBudgets() {
        WebTestClient client = client();

        client.put().uri("/admin/api-keys/{id}/customer-budgets", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("defaultMonthlyUsd", 25, "overrides", Map.of("acme", 100)))
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.overrides.acme").isEqualTo(100);

        assertThat(store.find(KEY.toString()).limitFor("acme")).contains(new BigDecimal("100"));
        assertThat(store.find(KEY.toString()).limitFor("globex")).contains(new BigDecimal("25"));
        client.get().uri("/admin/api-keys/{id}/customer-budgets", KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.defaultMonthlyUsd").isEqualTo(25);
    }

    @Test
    void aKeyWithNoBudgetsReadsAsNoDefaultAndNoOverrides() {
        client().get().uri("/admin/api-keys/{id}/customer-budgets", KEY)
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.defaultMonthlyUsd").doesNotExist()
                .jsonPath("$.overrides.length()").isEqualTo(0);
    }

    @Test
    void anUnknownKeyIsNotFound() {
        UUID unknown = UUID.randomUUID();

        client().put().uri("/admin/api-keys/{id}/customer-budgets", unknown)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("defaultMonthlyUsd", 5))
                .exchange()
                .expectStatus().isNotFound();
        client().get().uri("/admin/api-keys/{id}/customer-budgets", unknown).exchange().expectStatus().isNotFound();
    }

    @Test
    void aNegativeBudgetIsRejectedAndNothingIsStored() {
        client().put().uri("/admin/api-keys/{id}/customer-budgets", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("overrides", Map.of("acme", -1)))
                .exchange()
                .expectStatus().isBadRequest();

        assertThat(store.find(KEY.toString())).isEqualTo(CustomerBudgets.NONE);
    }
}
