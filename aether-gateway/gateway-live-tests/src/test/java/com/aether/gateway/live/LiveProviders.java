package com.aether.gateway.live;

import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.azure.AzureCredential;
import com.aether.gateway.providers.azure.AzureOpenAiAdapter;
import com.aether.gateway.providers.azure.AzureOpenAiSettings;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockConverseAdapter;
import com.aether.gateway.providers.bedrock.BedrockSettings;
import com.aether.gateway.providers.gemini.GeminiAdapter;
import com.aether.gateway.providers.ollama.OllamaAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatiblePreset;
import com.aether.gateway.providers.vertex.ServiceAccountKey;
import com.aether.gateway.providers.vertex.ServiceAccountTokenSource;
import com.aether.gateway.providers.vertex.TokenEndpointPolicy;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.providers.vertex.VertexPublisher;
import com.aether.gateway.providers.vertex.VertexSettings;

import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * Every provider type the gateway ships an adapter for that has a server
 * to verify against, with the cheapest model that is expected to answer a
 * tiny prompt and call a tool. The hosted ones need credentials. Ollama
 * needs none, only the address of a server that has the two default
 * models pulled, which is what the nightly workflow starts on its runner.
 * The in-process types (echo, mock) have nothing to drift, so they are
 * not here. Model defaults go stale as providers retire models: every one
 * is overridable (see docs/guides/live-verification.md).
 */
final class LiveProviders {

    static final String AWS_ACCESS_KEY_ID = "AETHER_LIVE_AWS_ACCESS_KEY_ID";
    static final String AWS_SECRET_ACCESS_KEY = "AETHER_LIVE_AWS_SECRET_ACCESS_KEY";
    static final String AWS_SESSION_TOKEN = "AETHER_LIVE_AWS_SESSION_TOKEN";
    static final String AWS_REGION = "AETHER_LIVE_AWS_REGION";
    static final String VERTEX_SERVICE_ACCOUNT = "AETHER_LIVE_VERTEX_SERVICE_ACCOUNT";
    static final String VERTEX_PROJECT = "AETHER_LIVE_VERTEX_PROJECT";
    static final String VERTEX_REGION = "AETHER_LIVE_VERTEX_REGION";
    static final String AZURE_ENDPOINT = "AETHER_LIVE_AZURE_OPENAI_ENDPOINT";
    static final String AZURE_API_KEY = "AETHER_LIVE_AZURE_OPENAI_API_KEY";
    static final String AZURE_API_VERSION = "AETHER_LIVE_AZURE_OPENAI_API_VERSION";
    static final String OLLAMA_BASE_URL = "AETHER_LIVE_OLLAMA_BASE_URL";

    private static final String DEFAULT_AWS_REGION = "us-east-1";
    private static final String DEFAULT_VERTEX_REGION = "us-east5";

    @FunctionalInterface
    private interface KeyedAdapter {
        ProviderAdapter create(String name, String baseUrl, String apiKey, GuardedHttp http);
    }

    private static final List<LiveProvider> ALL = List.of(
            keyed("openai", "https://api.openai.com/v1", "gpt-4.1-mini", true, "text-embedding-3-small", true,
                    (name, baseUrl, apiKey, http) -> new OpenAiCompatibleAdapter(
                            name, baseUrl, apiKey, OpenAiCompatiblePreset.OPENAI, http.rest(), http.web())),
            keyed("anthropic", "https://api.anthropic.com/v1", "claude-haiku-5-5", false, null, false,
                    (name, baseUrl, apiKey, http) -> new AnthropicAdapter(
                            name, baseUrl, apiKey, LiveChecks.MAX_OUTPUT_TOKENS, http.rest(), http.web())),
            keyed("gemini", "https://generativelanguage.googleapis.com", "gemini-3.5-flash-lite", true, "gemini-embedding-001", false,
                    (name, baseUrl, apiKey, http) -> new GeminiAdapter(name, baseUrl, apiKey, http.rest(), http.web())),
            vertex("vertex", VertexPublisher.ANTHROPIC, "claude-haiku-4-5@20251001"),
            vertex("vertex-google", VertexPublisher.GOOGLE, "gemini-3.5-flash-lite"),
            bedrock("bedrock", "us.anthropic.claude-haiku-4-5-20251001-v1:0",
                    (settings, http) -> new BedrockAdapter(settings, Clock.systemUTC(), http.rest(), http.web())),
            bedrock("bedrock-converse", "us.amazon.nova-micro-v1:0",
                    (settings, http) -> new BedrockConverseAdapter(settings, Clock.systemUTC(), http.rest(), http.web())),
            new LiveProvider("azure-openai", List.of(AZURE_ENDPOINT, AZURE_API_KEY), List.of(AZURE_ENDPOINT, AZURE_API_KEY), "gpt-4.1-mini",
                    true, "text-embedding-3-small", false, true,
                    (env, http) -> new AzureOpenAiAdapter(
                            new AzureOpenAiSettings("live-azure-openai", env.get(AZURE_ENDPOINT).orElseThrow(),
                                    env.get(AZURE_API_VERSION).orElse(null), Map.of()),
                            AzureCredential.apiKey(env.get(AZURE_API_KEY).orElseThrow()), http.rest(), http.web())),
            preset("groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-20b", null),
            preset("mistral", "https://api.mistral.ai/v1", "mistral-small-latest", "mistral-embed"),
            preset("openrouter", "https://openrouter.ai/api/v1", "openai/gpt-4.1-mini", "openai/text-embedding-3-small"),
            preset("deepseek", "https://api.deepseek.com", "deepseek-flash", null),
            preset("xai", "https://api.x.ai/v1", "grok-4.3", null),
            preset("together", "https://api.together.ai/v1", "openai/gpt-oss-20b", null),
            preset("cohere", "https://api.cohere.ai/compatibility/v1", "command-r7b-12-2024", "embed-v4.0"),
            new LiveProvider("ollama", List.of(OLLAMA_BASE_URL), List.of(), "qwen2.5:0.5b-instruct-q4_K_M", true, "all-minilm:22m-l6-v2-fp16", false, false,
                    (env, http) -> new OllamaAdapter("live-ollama", env.get(OLLAMA_BASE_URL).orElseThrow(), null, http.rest(), http.web())));

    private LiveProviders() {
    }

    static List<LiveProvider> all() {
        return ALL;
    }

    static LiveProvider byId(String id) {
        return ALL.stream().filter(provider -> provider.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown live provider '" + id + "'; expected one of "
                        + ALL.stream().map(LiveProvider::id).toList()));
    }

    private static LiveProvider keyed(String id, String defaultBaseUrl, String defaultModel, boolean embeddings,
                                      String defaultEmbeddingModel, boolean mockable, KeyedAdapter adapter) {
        String prefix = LiveEnv.PREFIX + id.toUpperCase(java.util.Locale.ROOT).replace('-', '_');
        List<String> apiKey = List.of(prefix + "_API_KEY");
        return new LiveProvider(id, apiKey, apiKey, defaultModel, embeddings, defaultEmbeddingModel, mockable, true,
                (env, http) -> adapter.create("live-" + id, env.get(prefix + "_BASE_URL", defaultBaseUrl),
                        env.get(prefix + "_API_KEY").orElseThrow(), http));
    }

    private static LiveProvider preset(String type, String defaultBaseUrl, String defaultModel, String defaultEmbeddingModel) {
        OpenAiCompatiblePreset preset = OpenAiCompatiblePreset.forType(type);
        return keyed(type, defaultBaseUrl, defaultModel, preset.embeddings(), defaultEmbeddingModel, true,
                (name, baseUrl, apiKey, http) -> new OpenAiCompatibleAdapter(name, baseUrl, apiKey, preset, http.rest(), http.web()));
    }

    private static LiveProvider bedrock(String id, String defaultModel, BiFunction<BedrockSettings, GuardedHttp, ProviderAdapter> adapter) {
        return new LiveProvider(id, List.of(AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY),
                List.of(AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY, AWS_SESSION_TOKEN), defaultModel, false, null, false, true,
                (env, http) -> {
                    String region = env.get(AWS_REGION, DEFAULT_AWS_REGION);
                    var credentials = new AwsCredentials(env.get(AWS_ACCESS_KEY_ID).orElseThrow(),
                            env.get(AWS_SECRET_ACCESS_KEY).orElseThrow(), env.get(AWS_SESSION_TOKEN).orElse(null));
                    return adapter.apply(new BedrockSettings("live-" + id, "https://bedrock-runtime." + region + ".amazonaws.com", region,
                            AwsCredentialsProvider.fixed(credentials), LiveChecks.MAX_OUTPUT_TOKENS), http);
                });
    }

    private static LiveProvider vertex(String id, VertexPublisher publisher, String defaultModel) {
        List<String> credentials = List.of(VERTEX_SERVICE_ACCOUNT, VERTEX_PROJECT);
        return new LiveProvider(id, credentials, credentials, defaultModel, false, null, false, true,
                (env, http) -> {
                    String region = env.get(VERTEX_REGION, DEFAULT_VERTEX_REGION);
                    String baseUrl = "global".equals(region)
                            ? "https://aiplatform.googleapis.com"
                            : "https://" + region + "-aiplatform.googleapis.com";
                    ServiceAccountKey key = ServiceAccountKey.fromEnvValue(env.get(VERTEX_SERVICE_ACCOUNT).orElseThrow());
                    TokenEndpointPolicy.defaults().check(key.tokenUri());
                    return new VertexAdapter(
                            new VertexSettings("live-" + id, baseUrl, env.get(VERTEX_PROJECT).orElseThrow(), region,
                                    LiveChecks.MAX_OUTPUT_TOKENS, publisher),
                            new ServiceAccountTokenSource(key, Clock.systemUTC(), http.rest()), http.rest(), http.web());
                });
    }
}
