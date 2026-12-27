package com.aether.gateway.router.credentials;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ProviderAdapter;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StoredCredentialProviderAdapterTest {

    private static final ChatCompletionRequest REQUEST =
            new ChatCompletionRequest("m", List.of(new ChatMessage("user", "hi")), false);

    private record KeyedAdapter(String providerName, String apiKey, List<String> keysUsed) implements ProviderAdapter {
        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            keysUsed.add(apiKey);
            return null;
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            keysUsed.add(apiKey);
            return null;
        }
    }

    private final AtomicReference<String> stored = new AtomicReference<>("key-one");
    private final List<String> keysUsed = new ArrayList<>();
    private final List<String> builds = new ArrayList<>();

    private StoredCredentialProviderAdapter adapter() {
        return new StoredCredentialProviderAdapter("openai-team-a", "team-a-key",
                ref -> Optional.ofNullable(stored.get()),
                key -> {
                    builds.add(key);
                    return new KeyedAdapter("openai-team-a", key, keysUsed);
                });
    }

    @Test
    void callsUpstreamWithTheStoredKey() {
        StoredCredentialProviderAdapter adapter = adapter();

        adapter.invoke(REQUEST);
        adapter.invokeStreaming(REQUEST);

        assertThat(adapter.providerName()).isEqualTo("openai-team-a");
        assertThat(keysUsed).containsExactly("key-one", "key-one");
        assertThat(builds).hasSize(1);
    }

    @Test
    void aRotatedKeyTakesEffectOnTheNextRequest() {
        StoredCredentialProviderAdapter adapter = adapter();
        adapter.invoke(REQUEST);

        stored.set("key-two");
        adapter.invoke(REQUEST);

        assertThat(keysUsed).containsExactly("key-one", "key-two");
    }

    @Test
    void aMissingCredentialFailsTheCallWithoutBuildingAnAdapter() {
        stored.set(null);
        StoredCredentialProviderAdapter adapter = adapter();

        assertThatThrownBy(() -> adapter.invoke(REQUEST))
                .isInstanceOf(ProviderCredentialUnavailableException.class)
                .hasMessageContaining("team-a-key")
                .hasMessageContaining("openai-team-a");
        assertThat(builds).isEmpty();
    }

    @Test
    void aProvidersOwnMissingCredentialAnswersCredentialsMissingOnEveryKindOfCallSoTheChainMovesOn() {
        stored.set(null);
        StoredCredentialProviderAdapter adapter = StoredCredentialProviderAdapter.passingOverWhenMissing("openai-team-a", "team-a-key",
                ref -> Optional.ofNullable(stored.get()),
                key -> {
                    builds.add(key);
                    return new KeyedAdapter("openai-team-a", key, keysUsed);
                });

        assertThat(adapter.invoke(REQUEST)).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("provider_credentials_missing");
            assertThat(error.message()).isEqualTo("No credentials configured for provider 'openai-team-a'");
        });
        assertThat(adapter.embed(new com.aether.gateway.core.domain.EmbeddingRequest("m", List.of("hi"), null)))
                .isInstanceOfSatisfying(com.aether.gateway.core.domain.EmbeddingOutcome.Failure.class,
                        failure -> assertThat(failure.error().errorCode()).isEqualTo("provider_credentials_missing"));
        assertThat(adapter.batches()).isEmpty();
        assertThat(adapter.countInputTokens(REQUEST)).isEmpty();
        assertThat(builds).isEmpty();
    }

    @Test
    void aProvidersOwnCredentialThatCannotBeReadIsPassedOverTheSameWay() {
        StoredCredentialProviderAdapter adapter = StoredCredentialProviderAdapter.passingOverWhenMissing("openai-team-a", "team-a-key",
                ref -> {
                    throw new com.aether.gateway.core.domain.credentials.CredentialStorageDisabledException();
                },
                key -> new KeyedAdapter("openai-team-a", key, keysUsed));

        assertThat(adapter.invoke(REQUEST)).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                error -> assertThat(error.errorCode()).isEqualTo("provider_credentials_missing"));
    }
}
