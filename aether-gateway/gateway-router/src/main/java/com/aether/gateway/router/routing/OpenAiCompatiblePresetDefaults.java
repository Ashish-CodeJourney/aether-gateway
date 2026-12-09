package com.aether.gateway.router.routing;

import java.util.Map;

/**
 * Issue #117: the public endpoint and conventional API key variable of each
 * named OpenAI-compatible provider, so a routing.yaml entry needs only its
 * {@code type}. Explicit {@code baseUrl} and {@code apiKeyEnvVar} still win.
 */
final class OpenAiCompatiblePresetDefaults {

    private record Defaults(String baseUrl, String apiKeyEnvVar) {
    }

    private static final Map<String, Defaults> PRESETS = Map.of(
            "openrouter", new Defaults("https://openrouter.ai/api/v1", "OPENROUTER_API_KEY"),
            "mistral", new Defaults("https://api.mistral.ai/v1", "MISTRAL_API_KEY"),
            "deepseek", new Defaults("https://api.deepseek.com", "DEEPSEEK_API_KEY"),
            "xai", new Defaults("https://api.x.ai/v1", "XAI_API_KEY"),
            "together", new Defaults("https://api.together.ai/v1", "TOGETHER_API_KEY"),
            "groq", new Defaults("https://api.groq.com/openai/v1", "GROQ_API_KEY"),
            "cohere", new Defaults("https://api.cohere.ai/compatibility/v1", "COHERE_API_KEY"));

    private OpenAiCompatiblePresetDefaults() {
    }

    static String baseUrl(String type) {
        Defaults defaults = PRESETS.get(type);
        return defaults == null ? null : defaults.baseUrl();
    }

    static String apiKeyEnvVar(String type) {
        Defaults defaults = PRESETS.get(type);
        return defaults == null ? null : defaults.apiKeyEnvVar();
    }
}
