package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.port.PiiPolicyAdminPort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class PiiPolicyAdminControllerTest {

    private static final String KEY = "11111111-1111-1111-1111-111111111111";

    private static final class FakePolicies implements PiiPolicyAdminPort {
        private final Map<String, PiiPolicy> byKey = new ConcurrentHashMap<>(Map.of(KEY, PiiPolicy.OFF));

        @Override
        public Optional<PiiPolicy> find(String keyId) {
            return Optional.ofNullable(byKey.get(keyId));
        }

        @Override
        public boolean update(String keyId, PiiPolicy policy) {
            return byKey.computeIfPresent(keyId, (k, v) -> policy) != null;
        }
    }

    private static WebTestClient clientFor(FakePolicies policies) {
        return WebTestClient.bindToController(new PiiPolicyAdminController(policies, Schedulers.immediate())).build();
    }

    private static WebTestClient.ResponseSpec put(FakePolicies policies, String key, String body) {
        return clientFor(policies).put().uri("/admin/api-keys/{id}/pii-policy", key)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    @Test
    void readsAKeysPolicyWithItsCategoriesInStableOrder() {
        var policies = new FakePolicies();
        policies.update(KEY, new PiiPolicy(PiiMode.MASK, EnumSet.of(PiiCategory.SSN, PiiCategory.EMAIL)));

        clientFor(policies).get().uri("/admin/api-keys/{id}/pii-policy", KEY).exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.mode").isEqualTo("mask")
                .jsonPath("$.categories[0]").isEqualTo("EMAIL")
                .jsonPath("$.categories[1]").isEqualTo("SSN");
    }

    @Test
    void updatesThePolicyWithChosenCategories() {
        var policies = new FakePolicies();

        put(policies, KEY, "{\"mode\":\"Redact\",\"categories\":[\"email\",\"ip_address\"]}")
                .expectStatus().isOk()
                .expectBody().jsonPath("$.mode").isEqualTo("redact");

        assertThat(policies.find(KEY)).contains(new PiiPolicy(PiiMode.REDACT, EnumSet.of(PiiCategory.EMAIL, PiiCategory.IP_ADDRESS)));
    }

    @Test
    void omittingCategoriesProtectsEveryCategory() {
        var policies = new FakePolicies();

        put(policies, KEY, "{\"mode\":\"block\"}").expectStatus().isOk();

        assertThat(policies.find(KEY)).contains(PiiPolicy.of(PiiMode.BLOCK));
    }

    @Test
    void rejectsAnUnknownModeOrCategoryAsABadRequest() {
        var policies = new FakePolicies();

        put(policies, KEY, "{\"mode\":\"scrub\"}").expectStatus().isBadRequest()
                .expectBody(String.class).value(body -> assertThat(body).contains("off, redact, mask, block"));
        put(policies, KEY, "{\"mode\":\"mask\",\"categories\":[\"passport\"]}").expectStatus().isBadRequest();
        put(policies, KEY, "{}").expectStatus().isBadRequest();

        assertThat(policies.find(KEY)).contains(PiiPolicy.OFF);
    }

    @Test
    void anUnknownKeyIsNotFound() {
        var policies = new FakePolicies();
        String unknown = "22222222-2222-2222-2222-222222222222";

        clientFor(policies).get().uri("/admin/api-keys/{id}/pii-policy", unknown).exchange().expectStatus().isNotFound();
        put(policies, unknown, "{\"mode\":\"mask\"}").expectStatus().isNotFound();
    }
}
