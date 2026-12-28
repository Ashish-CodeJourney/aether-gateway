package com.aether.gateway.testkit.junit;

import com.aether.gateway.core.port.ProviderAdapter;

import java.util.List;

/**
 * Creates the real provider adapters an {@link AetherReplay} test
 * records from. The class named in {@code @AetherReplay(live = ...)}
 * needs a no-argument constructor. It is instantiated only when the mode
 * can record, so a replay run needs no API key and builds no HTTP client.
 *
 * <pre>{@code
 * public class LiveOpenAi implements LiveProviders {
 *     private final String apiKey = System.getenv("OPENAI_API_KEY");
 *
 *     public ProviderAdapter create(String providerName) {
 *         return new OpenAiCompatibleAdapter(providerName, "https://api.openai.com/v1", apiKey, OpenAiCompatiblePreset.OPENAI,
 *                 RestClient.builder(), WebClient.builder());
 *     }
 *
 *     public List<String> secrets() {
 *         return List.of(apiKey);
 *     }
 * }
 * }</pre>
 */
public interface LiveProviders {

    /** The real adapter for the provider of this name, one of {@link AetherTest#providers()}. Its {@code providerName()} must be that name. */
    ProviderAdapter create(String providerName);

    /** Values that must never be written to a cassette, such as the API keys the adapters use. */
    default List<String> secrets() {
        return List.of();
    }

    /** The default of {@link AetherReplay#live()}: no live providers, so the test can only replay. */
    final class None implements LiveProviders {

        @Override
        public ProviderAdapter create(String providerName) {
            throw new UnsupportedOperationException("no live providers are configured");
        }
    }
}
