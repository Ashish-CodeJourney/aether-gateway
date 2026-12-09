package com.aether.gateway.core.domain.credentials;

import com.aether.gateway.core.port.ProviderKeyMappingStorePort;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProviderKeyMappingsTest {

    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");

    private static final class CountingStore implements ProviderKeyMappingStorePort {
        private final Map<String, Map<String, String>> rows = new ConcurrentHashMap<>();
        private final AtomicInteger finds = new AtomicInteger();

        @Override
        public Map<String, String> find(String apiKeyId) {
            finds.incrementAndGet();
            return rows.getOrDefault(apiKeyId, Map.of());
        }

        @Override
        public void save(String apiKeyId, Map<String, String> mapping) {
            rows.put(apiKeyId, Map.copyOf(mapping));
        }
    }

    private final CountingStore store = new CountingStore();
    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);
    private final ProviderKeyMappings mappings = new ProviderKeyMappings(store, now::get, Duration.ofSeconds(30));

    @Test
    void aKeyMappedToACredentialForAProviderUsesIt() {
        mappings.replace("key-1", Map.of("openai-main", "team-a-openai"));

        assertThat(mappings.credentialFor("key-1", "openai-main")).contains("team-a-openai");
        assertThat(mappings.credentialFor("key-1", "anthropic-main")).isEmpty();
        assertThat(mappings.credentialFor("key-2", "openai-main")).isEmpty();
    }

    @Test
    void anUnauthenticatedCallHasNoMappingAndNeverReadsTheStore() {
        assertThat(mappings.credentialFor(null, "openai-main")).isEmpty();
        assertThat(store.finds).hasValue(0);
    }

    @Test
    void lookupsAreCachedForTheTtlAndAReplaceAppliesAtOnce() {
        mappings.replace("key-1", Map.of("openai-main", "team-a-openai"));
        mappings.credentialFor("key-1", "openai-main");
        mappings.credentialFor("key-1", "openai-main");
        assertThat(store.finds).hasValue(1);

        mappings.replace("key-1", Map.of("openai-main", "team-a-openai-2"));
        assertThat(mappings.credentialFor("key-1", "openai-main")).contains("team-a-openai-2");

        store.save("key-1", Map.of());
        now.set(NOW.plusSeconds(31));
        assertThat(mappings.credentialFor("key-1", "openai-main")).isEmpty();
    }

    @Test
    void malformedProviderOrCredentialNamesAreRefused() {
        assertThatThrownBy(() -> mappings.replace("key-1", Map.of("open ai", "x")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mappings.replace("key-1", Map.of("openai", "")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
