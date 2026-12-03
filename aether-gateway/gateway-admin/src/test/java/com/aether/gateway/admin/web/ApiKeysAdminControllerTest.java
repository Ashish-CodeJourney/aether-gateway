package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.ApiKeySummary;
import com.aether.gateway.core.domain.CreatedApiKey;
import com.aether.gateway.core.port.ApiKeyAdminPort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class ApiKeysAdminControllerTest {

    private static final String KEY = "11111111-1111-1111-1111-111111111111";
    private static final JsonMapper SNAKE_CASE = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    private static final class FakeKeys implements ApiKeyAdminPort {
        private final Map<String, ApiKeySummary> byId = new ConcurrentHashMap<>();

        FakeKeys with(Integer maxReasoningBudgetTokens) {
            byId.put(KEY, summary(KEY, "existing", maxReasoningBudgetTokens));
            return this;
        }

        @Override
        public CreatedApiKey create(String name, List<String> tags, Integer rpsLimit, Integer concurrencyLimit,
                                    Long monthlyTokenBudget, Integer maxReasoningBudgetTokens) {
            ApiKeySummary created = summary("22222222-2222-2222-2222-222222222222", name, maxReasoningBudgetTokens);
            byId.put(created.id(), created);
            return new CreatedApiKey(created, "aeth_raw");
        }

        @Override
        public List<ApiKeySummary> list() {
            return List.copyOf(byId.values());
        }

        @Override
        public Optional<ApiKeySummary> update(String id, Boolean enabled, Integer rpsLimit, Integer concurrencyLimit,
                                              Long monthlyTokenBudget, Integer maxReasoningBudgetTokens) {
            return Optional.ofNullable(byId.computeIfPresent(id, (k, current) -> summary(id, current.name(),
                    maxReasoningBudgetTokens != null ? maxReasoningBudgetTokens : current.maxReasoningBudgetTokens())));
        }

        @Override
        public boolean delete(String id) {
            return byId.remove(id) != null;
        }

        private static ApiKeySummary summary(String id, String name, Integer maxReasoningBudgetTokens) {
            return new ApiKeySummary(id, name, "aeth_abcdefg", List.of(), null, null, null, null, true,
                    Instant.parse("2026-12-01T00:00:00Z"), maxReasoningBudgetTokens);
        }
    }

    private static WebTestClient clientFor(FakeKeys keys) {
        return WebTestClient.bindToController(new ApiKeysAdminController(keys, Schedulers.immediate()))
                .httpMessageCodecs(codecs -> {
                    codecs.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder(SNAKE_CASE));
                    codecs.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder(SNAKE_CASE));
                })
                .build();
    }

    private static WebTestClient.ResponseSpec create(FakeKeys keys, String body) {
        return clientFor(keys).post().uri("/admin/api-keys")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    private static WebTestClient.ResponseSpec patch(FakeKeys keys, String body) {
        return clientFor(keys).patch().uri("/admin/api-keys/{id}", KEY)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    @Test
    void createsAKeyWithAReasoningBudgetCap() {
        var keys = new FakeKeys();

        create(keys, "{\"name\":\"capped\",\"max_reasoning_budget_tokens\":8192}")
                .expectStatus().isCreated()
                .expectBody().jsonPath("$.summary.max_reasoning_budget_tokens").isEqualTo(8192);

        assertThat(keys.list()).singleElement().satisfies(k -> assertThat(k.maxReasoningBudgetTokens()).isEqualTo(8192));
    }

    @Test
    void listsEachKeysReasoningBudgetCap() {
        clientFor(new FakeKeys().with(4096)).get().uri("/admin/api-keys").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$[0].max_reasoning_budget_tokens").isEqualTo(4096);
    }

    @Test
    void updatesAKeysReasoningBudgetCap() {
        var keys = new FakeKeys().with(4096);

        patch(keys, "{\"max_reasoning_budget_tokens\":16384}")
                .expectStatus().isOk()
                .expectBody().jsonPath("$.max_reasoning_budget_tokens").isEqualTo(16384);
    }

    @Test
    void rejectsANegativeReasoningBudgetCapOnCreateWithoutCreatingAKey() {
        var keys = new FakeKeys();

        create(keys, "{\"name\":\"bad\",\"max_reasoning_budget_tokens\":-1}")
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").value(detail -> assertThat(detail.toString()).contains("max_reasoning_budget_tokens"));

        assertThat(keys.list()).isEmpty();
    }

    @Test
    void rejectsANegativeReasoningBudgetCapOnUpdateLeavingTheKeyUnchanged() {
        var keys = new FakeKeys().with(4096);

        patch(keys, "{\"max_reasoning_budget_tokens\":-5}").expectStatus().isBadRequest();

        assertThat(keys.list()).singleElement().satisfies(k -> assertThat(k.maxReasoningBudgetTokens()).isEqualTo(4096));
    }

    @Test
    void acceptsAZeroCapWhichAllowsNoReasoning() {
        create(new FakeKeys(), "{\"name\":\"no-reasoning\",\"max_reasoning_budget_tokens\":0}")
                .expectStatus().isCreated()
                .expectBody().jsonPath("$.summary.max_reasoning_budget_tokens").isEqualTo(0);
    }
}
