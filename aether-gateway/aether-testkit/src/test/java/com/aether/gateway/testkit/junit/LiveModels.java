package com.aether.gateway.testkit.junit;

import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.Objects;

/** The LiveProviders example of docs/guides/testkit.md, kept compiling here. A replay run never instantiates it. */
public class LiveModels implements LiveProviders {

    private final String openAiKey = Objects.requireNonNull(System.getenv("OPENAI_API_KEY"), "OPENAI_API_KEY is not set");
    private final String anthropicKey = Objects.requireNonNull(System.getenv("ANTHROPIC_API_KEY"), "ANTHROPIC_API_KEY is not set");

    @Override
    public ProviderAdapter create(String providerName) {
        return switch (providerName) {
            case "primary" -> new OpenAiCompatibleAdapter(
                    providerName, "https://api.openai.com/v1", openAiKey, RestClient.builder(), WebClient.builder());
            case "fallback" -> new AnthropicAdapter(
                    providerName, "https://api.anthropic.com/v1", anthropicKey, 1024, RestClient.builder(), WebClient.builder());
            default -> throw new IllegalArgumentException("No live provider named " + providerName);
        };
    }

    @Override
    public List<String> secrets() {
        return List.of(openAiKey, anthropicKey);
    }
}
