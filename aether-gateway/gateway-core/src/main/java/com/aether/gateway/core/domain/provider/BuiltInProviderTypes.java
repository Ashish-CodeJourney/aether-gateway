package com.aether.gateway.core.domain.provider;

import java.util.Set;
import java.util.TreeSet;

/**
 * Issue #170: the provider {@code type} names in routing.yaml that the
 * gateway builds an adapter for itself. Any other name belongs to a
 * registered {@link com.aether.gateway.core.port.ProviderAdapterFactory}.
 */
public final class BuiltInProviderTypes {

    public static final Set<String> ALL = Set.of(
            "mock", "echo", "ollama", "gemini", "anthropic", "openai", "openai-compatible", "azure-openai",
            "bedrock", "bedrock-converse", "vertex",
            "openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere");

    private BuiltInProviderTypes() {
    }

    public static boolean contains(String type) {
        return ALL.contains(type);
    }

    /** In alphabetical order, for messages a person reads. */
    public static Set<String> sorted() {
        return new TreeSet<>(ALL);
    }
}
