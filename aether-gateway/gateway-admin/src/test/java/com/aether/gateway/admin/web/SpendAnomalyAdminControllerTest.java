package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.anomaly.AnomalyAction;
import com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor;
import com.aether.gateway.core.domain.anomaly.SpendAnomalySettings;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import com.aether.gateway.core.port.SpendAnomalyNotifierPort;
import com.aether.gateway.quota.inmemory.InMemorySpendAnomalyStore;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SpendAnomalyAdminControllerTest {

    private static final UUID KEY = UUID.fromString("6a2f4c1e-0000-4000-8000-000000000116");

    private final InMemorySpendAnomalyStore store = new InMemorySpendAnomalyStore();

    private WebTestClient client() {
        ApiKeyAdminPort keys = mock(ApiKeyAdminPort.class);
        when(keys.list()).thenReturn(List.of(new ApiKeySummary(KEY.toString(), "agent", "aeth_abc", List.of(), null, null, null, null, true,
                Instant.parse("2026-12-01T00:00:00Z"))));
        var monitor = new SpendAnomalyMonitor(store, SpendAnomalyNotifierPort.NONE, Clock.systemUTC(), Duration.ofMinutes(5), Duration.ofHours(24));
        return WebTestClient.bindToController(new SpendAnomalyAdminController(store, monitor, keys, Schedulers.immediate())).build();
    }

    @Test
    void anOperatorWatchesAKeyAndReadsItsState() {
        WebTestClient client = client();

        client.put().uri("/admin/api-keys/{id}/spend-anomaly", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("anomalyAction", "block", "multiplier", 4, "minSpendUsd", 2.5))
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.anomalyAction").isEqualTo("block")
                .jsonPath("$.paused").isEqualTo(false)
                .jsonPath("$.alertCount").isEqualTo(0);

        assertThat(store.find(KEY.toString())).hasValueSatisfying(state -> {
            assertThat(state.settings().multiplier()).isEqualByComparingTo("4");
            assertThat(state.settings().minSpendUsd()).isEqualByComparingTo("2.5");
        });
        client.get().uri("/admin/api-keys/{id}/spend-anomaly", KEY).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.multiplier").isEqualTo(4);
    }

    @Test
    void multiplierAndFloorHaveDefaults() {
        client().put().uri("/admin/api-keys/{id}/spend-anomaly", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("anomalyAction", "alert"))
                .exchange()
                .expectStatus().isOk();

        assertThat(store.find(KEY.toString())).hasValueSatisfying(state -> {
            assertThat(state.settings().multiplier()).isEqualByComparingTo("5");
            assertThat(state.settings().minSpendUsd()).isEqualByComparingTo("1");
        });
    }

    @Test
    void anOperatorUnpausesAPausedKey() {
        store.configure(KEY.toString(), new SpendAnomalySettings(AnomalyAction.BLOCK, new BigDecimal("3"), BigDecimal.ONE));
        store.recordAlert(KEY.toString(), Instant.now(), true);

        client().post().uri("/admin/api-keys/{id}/spend-anomaly/unpause", KEY).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.paused").isEqualTo(false).jsonPath("$.alertCount").isEqualTo(1);

        assertThat(store.find(KEY.toString())).hasValueSatisfying(state -> assertThat(state.paused()).isFalse());
    }

    @Test
    void removingTheSettingsStopsWatching() {
        store.configure(KEY.toString(), new SpendAnomalySettings(AnomalyAction.BLOCK, new BigDecimal("3"), BigDecimal.ONE));
        WebTestClient client = client();

        client.delete().uri("/admin/api-keys/{id}/spend-anomaly", KEY).exchange().expectStatus().isNoContent();

        client.get().uri("/admin/api-keys/{id}/spend-anomaly", KEY).exchange().expectStatus().isNotFound();
    }

    @Test
    void anInvalidActionOrMultiplierIsA400() {
        WebTestClient client = client();

        client.put().uri("/admin/api-keys/{id}/spend-anomaly", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("anomalyAction", "explode"))
                .exchange()
                .expectStatus().isBadRequest();
        client.put().uri("/admin/api-keys/{id}/spend-anomaly", KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("anomalyAction", "alert", "multiplier", 1))
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void anUnknownKeyIs404() {
        client().put().uri("/admin/api-keys/{id}/spend-anomaly", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("anomalyAction", "alert"))
                .exchange()
                .expectStatus().isNotFound();
    }
}
