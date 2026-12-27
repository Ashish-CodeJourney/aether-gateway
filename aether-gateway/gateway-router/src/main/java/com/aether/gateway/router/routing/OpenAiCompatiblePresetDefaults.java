package com.aether.gateway.router.routing;

import java.util.Map;

/**
 * Issue #117: the conventional API key variable of each named
 * OpenAI-compatible provider, so a routing.yaml entry needs only its
 * {@code type}. An explicit {@code apiKeyEnvVar} still wins. Each one's
 * public endpoint is in
 * {@link com.aether.gateway.core.domain.provider.BuiltInProviderTypes}.
 */
final class OpenAiCompatiblePresetDefaults {

    private static final Map<String, String> API_KEY_ENV_VARS = Map.of(
            "openrouter", "OPENROUTER_API_KEY",
            "mistral", "MISTRAL_API_KEY",
            "deepseek", "DEEPSEEK_API_KEY",
            "xai", "XAI_API_KEY",
            "together", "TOGETHER_API_KEY",
            "groq", "GROQ_API_KEY",
            "cohere", "COHERE_API_KEY");

    private OpenAiCompatiblePresetDefaults() {
    }

    static String apiKeyEnvVar(String type) {
        return API_KEY_ENV_VARS.get(type);
    }
}
