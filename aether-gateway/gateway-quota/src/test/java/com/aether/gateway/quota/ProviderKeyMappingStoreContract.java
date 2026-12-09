package com.aether.gateway.quota;

import com.aether.gateway.core.port.ProviderKeyMappingStorePort;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class ProviderKeyMappingStoreContract {

    protected abstract ProviderKeyMappingStorePort store();

    protected abstract String existingKeyId();

    @Test
    void aKeyWithNoMappingUsesEveryProvidersOwnCredential() {
        assertThat(store().find(existingKeyId())).isEmpty();
    }

    @Test
    void aStoredMappingIsReturnedForThatKey() {
        String keyId = existingKeyId();

        store().save(keyId, Map.of("openai-main", "team-a-openai", "anthropic-main", "team-a-anthropic"));

        assertThat(store().find(keyId)).containsExactlyInAnyOrderEntriesOf(
                Map.of("openai-main", "team-a-openai", "anthropic-main", "team-a-anthropic"));
    }

    @Test
    void savingAgainReplacesTheWholeMapping() {
        String keyId = existingKeyId();
        store().save(keyId, Map.of("openai-main", "team-a-openai", "groq", "team-a-groq"));

        store().save(keyId, Map.of("groq", "team-a-groq-2"));

        assertThat(store().find(keyId)).containsExactlyEntriesOf(Map.of("groq", "team-a-groq-2"));
    }

    @Test
    void savingAnEmptyMappingClearsIt() {
        String keyId = existingKeyId();
        store().save(keyId, Map.of("openai-main", "team-a-openai"));

        store().save(keyId, Map.of());

        assertThat(store().find(keyId)).isEmpty();
    }

    @Test
    void aMappingIsScopedToItsKey() {
        store().save(existingKeyId(), Map.of("openai-main", "team-a-openai"));

        assertThat(store().find(existingKeyId())).isEmpty();
    }
}
