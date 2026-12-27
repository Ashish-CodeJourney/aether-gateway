package com.aether.gateway.core.domain.provider;

import com.aether.gateway.core.domain.provider.ProviderTypeSettings.BaseUrl;
import com.aether.gateway.core.domain.provider.ProviderTypeSettings.Required;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Issue #170: the provider {@code type} names in routing.yaml that the
 * gateway builds an adapter for itself. Any other name belongs to a
 * registered {@link com.aether.gateway.core.port.ProviderAdapterFactory}.
 *
 * <p>Issue #196: each type also declares, in {@link #settings()}, where
 * its base URL comes from and which settings it requires.
 */
public final class BuiltInProviderTypes {

    private static final Required BEDROCK_REGION = new Required(List.of("region"), "the AWS region, for example us-east-1");

    private static final List<ProviderTypeSettings> SETTINGS = List.of(
            requiresBaseUrl("mock", "the address of a running mock-provider test server;"
                    + " for a provider that answers in-process with no server use type: echo"),
            new ProviderTypeSettings("echo", BaseUrl.NOT_APPLICABLE, null, List.of()),
            requiresBaseUrl("ollama", "the address of your Ollama server, for example http://localhost:11434"),
            requiresBaseUrl("openai-compatible", "the base URL of the OpenAI-compatible endpoint, version segment included,"
                    + " for example http://vllm:8000/v1"),
            defaultsTo("openai", "https://api.openai.com/v1"),
            defaultsTo("anthropic", "https://api.anthropic.com/v1"),
            defaultsTo("gemini", "https://generativelanguage.googleapis.com"),
            defaultsTo("openrouter", "https://openrouter.ai/api/v1"),
            defaultsTo("mistral", "https://api.mistral.ai/v1"),
            defaultsTo("deepseek", "https://api.deepseek.com"),
            defaultsTo("xai", "https://api.x.ai/v1"),
            defaultsTo("together", "https://api.together.ai/v1"),
            defaultsTo("groq", "https://api.groq.com/openai/v1"),
            defaultsTo("cohere", "https://api.cohere.ai/compatibility/v1"),
            derived("azure-openai", "https://{resource}.openai.azure.com",
                    new Required(List.of("resource", "endpoint"), "the Azure OpenAI resource name, or the full endpoint URL")),
            derived("bedrock", "https://bedrock-runtime.{region}.amazonaws.com", BEDROCK_REGION),
            derived("bedrock-converse", "https://bedrock-runtime.{region}.amazonaws.com", BEDROCK_REGION),
            derived("vertex", "https://{region}-aiplatform.googleapis.com",
                    new Required(List.of("region"), "the Google Cloud location, for example us-central1 or global"),
                    new Required(List.of("project"), "the Google Cloud project ID")));

    public static final Set<String> ALL = SETTINGS.stream().map(ProviderTypeSettings::type).collect(Collectors.toUnmodifiableSet());

    private BuiltInProviderTypes() {
    }

    public static boolean contains(String type) {
        return ALL.contains(type);
    }

    /** In alphabetical order, for messages a person reads. */
    public static Set<String> sorted() {
        return new TreeSet<>(ALL);
    }

    /** One row per built-in type, in alphabetical order. */
    public static List<ProviderTypeSettings> settings() {
        return SETTINGS.stream().sorted(Comparator.comparing(ProviderTypeSettings::type)).toList();
    }

    /** Empty for a custom type: its factory decides what it needs. */
    public static Optional<ProviderTypeSettings> settingsOf(String type) {
        return SETTINGS.stream().filter(row -> row.type().equals(type)).findFirst();
    }

    private static ProviderTypeSettings requiresBaseUrl(String type, String meaning) {
        return new ProviderTypeSettings(type, BaseUrl.REQUIRED, null, List.of(new Required(List.of("baseUrl"), meaning)));
    }

    private static ProviderTypeSettings defaultsTo(String type, String endpoint) {
        return new ProviderTypeSettings(type, BaseUrl.DEFAULT, endpoint, List.of());
    }

    private static ProviderTypeSettings derived(String type, String pattern, Required... required) {
        return new ProviderTypeSettings(type, BaseUrl.DERIVED, pattern, List.of(required));
    }
}
