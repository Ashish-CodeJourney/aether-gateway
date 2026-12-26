package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.router.routing.CloudSettings;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.ProviderConfig;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ProviderAdaptersTest {

    @TempDir
    Path home;

    @Test
    void bedrockConverseWithStaticCredentialsCallsTheConverseApi() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(CONVERSE_REPLY));
            var adapters = adapters(Map.of("MY_KEY_ID", "AKIDSTATIC", "MY_SECRET", "secret"));

            ProviderResponse response = adapters.apply(bedrockConverse(server, "static", "MY_KEY_ID", "MY_SECRET"))
                    .invoke(chat("meta.llama3"));

            assertThat(contentOf(response)).isEqualTo("Hello from Converse");
            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getPath()).isEqualTo("/model/meta.llama3/converse");
            assertThat(request.getHeader("Authorization")).contains("Credential=AKIDSTATIC/");
        }
    }

    @Test
    void bedrockConverseWithDefaultCredentialsUsesTheDefaultChain() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(CONVERSE_REPLY));
            var adapters = adapters(Map.of("AWS_ACCESS_KEY_ID", "AKIDCHAIN", "AWS_SECRET_ACCESS_KEY", "secret"));

            ProviderResponse response = adapters.apply(bedrockConverse(server, "default", "UNSET_ID", "UNSET_SECRET"))
                    .invoke(chat("meta.llama3"));

            assertThat(contentOf(response)).isEqualTo("Hello from Converse");
            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getPath()).isEqualTo("/model/meta.llama3/converse");
            assertThat(request.getHeader("Authorization")).contains("Credential=AKIDCHAIN/");
        }
    }

    @Test
    void vertexWithTheGooglePublisherCallsGemini() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(vertexStub());

            ProviderResponse response = adapters(metadataHost(server)).apply(vertex(server, "google")).invoke(chat("m1"));

            assertThat(contentOf(response)).isEqualTo("Hello from Gemini");
            assertThat(modelRequestPath(server))
                    .isEqualTo("/v1/projects/p1/locations/us-central1/publishers/google/models/m1:generateContent");
        }
    }

    @Test
    void vertexWithTheAnthropicPublisherKeepsCallingClaude() throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.setDispatcher(vertexStub());

            ProviderResponse response = adapters(metadataHost(server)).apply(vertex(server, "anthropic")).invoke(chat("m1"));

            assertThat(contentOf(response)).isEqualTo("Hello from Claude");
            assertThat(modelRequestPath(server))
                    .isEqualTo("/v1/projects/p1/locations/us-central1/publishers/anthropic/models/m1:rawPredict");
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"openrouter", "mistral", "deepseek", "xai", "together", "groq", "cohere"})
    void openAiCompatiblePresetsCallChatCompletionsWithTheirKey(String type) throws IOException, InterruptedException {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(OPENAI_REPLY));

            ProviderResponse response = adapters(Map.of("PRESET_KEY", "secret"))
                    .apply(new ProviderConfig(type, baseUrl(server), type, "PRESET_KEY")).invoke(chat("m1"));

            assertThat(contentOf(response)).isEqualTo("Hello from a preset");
            RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(request.getPath()).isEqualTo("/chat/completions");
            assertThat(request.getHeader("Authorization")).isEqualTo("Bearer secret");
        }
    }

    @org.junit.jupiter.api.Test
    void aPresetCarriesItsProvidersRefusals() throws IOException {
        try (MockWebServer server = new MockWebServer()) {
            var request = new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false, null, List.of(), null, null,
                    null, new com.aether.gateway.core.domain.ResponseFormat.JsonSchema("answer", "{\"type\":\"object\"}", true));

            ProviderResponse response = adapters(Map.of()).apply(new ProviderConfig("ds", baseUrl(server), "deepseek", null)).invoke(request);

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                    error -> assertThat(error.httpStatus()).isEqualTo(400));
            assertThat(server.getRequestCount()).isZero();
        }
    }

    @Test
    void aProviderWithCredentialsRefCallsUpstreamWithTheStoredKeyAndPicksUpARotation() throws Exception {
        try (MockWebServer server = new MockWebServer()) {
            server.enqueue(json(OPENAI_REPLY));
            server.enqueue(json(OPENAI_REPLY));
            var stored = new java.util.concurrent.atomic.AtomicReference<>("sk-stored-one");
            var adapters = adapters(Map.of(),
                    name -> "team-a-key".equals(name) ? java.util.Optional.of(stored.get()) : java.util.Optional.empty());
            var adapter = adapters.apply(new ProviderConfig("team-a", baseUrl(server), "openai-compatible", null,
                    CloudSettings.NONE, "team-a-key"));

            adapter.invoke(chat("m1"));
            stored.set("sk-stored-two");
            adapter.invoke(chat("m1"));

            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getHeader("Authorization")).isEqualTo("Bearer sk-stored-one");
            assertThat(server.takeRequest(5, TimeUnit.SECONDS).getHeader("Authorization")).isEqualTo("Bearer sk-stored-two");
        }
    }

    private static final String OPENAI_REPLY = """
            {"id":"c1","object":"chat.completion","created":1,"model":"m1",
             "choices":[{"index":0,"message":{"role":"assistant","content":"Hello from a preset"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}
            """;

    private ProviderAdapterResolver adapters(Map<String, String> env) {
        return adapters(env, name -> java.util.Optional.empty());
    }

    private ProviderAdapterResolver adapters(Map<String, String> env,
                                             java.util.function.Function<String, java.util.Optional<String>> storedCredentials) {
        return ProviderAdapters.resolver(new AetherProperties.Anthropic(4096, 0), List.of(),
                ProviderAdapterResolver.systemContext().withEnvironment(env).withUserHome(home), storedCredentials);
    }

    private static Map<String, String> metadataHost(MockWebServer server) {
        return Map.of("GCE_METADATA_HOST", server.getHostName() + ":" + server.getPort());
    }

    private static ProviderConfig bedrockConverse(MockWebServer server, String credentials, String keyIdEnv, String secretEnv) {
        return new ProviderConfig("converse", baseUrl(server), "bedrock-converse", null,
                new CloudSettings("us-east-1", null, keyIdEnv, secretEnv, "UNSET_TOKEN", null, null, credentials));
    }

    private static ProviderConfig vertex(MockWebServer server, String publisher) {
        return new ProviderConfig("vertex", baseUrl(server), "vertex", null,
                new CloudSettings("us-central1", "p1", null, null, null, null, publisher, "default"));
    }

    private static Dispatcher vertexStub() {
        return new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String path = request.getPath();
                if (path.startsWith("/computeMetadata/")) {
                    return json("{\"access_token\":\"tok\",\"expires_in\":3600,\"token_type\":\"Bearer\"}");
                }
                return json(path.endsWith(":generateContent") ? GEMINI_REPLY : CLAUDE_REPLY);
            }
        };
    }

    private static String modelRequestPath(MockWebServer server) throws InterruptedException {
        RecordedRequest request = server.takeRequest(5, TimeUnit.SECONDS);
        while (request.getPath().startsWith("/computeMetadata/")) {
            request = server.takeRequest(5, TimeUnit.SECONDS);
        }
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer tok");
        return request.getPath();
    }

    private static String contentOf(ProviderResponse response) {
        assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
        return ((ProviderResponse.Completion) response).response().choices().getFirst().message().content();
    }

    private static String baseUrl(MockWebServer server) {
        String url = server.url("/").toString();
        return url.substring(0, url.length() - 1);
    }

    private static ChatCompletionRequest chat(String model) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hello")), false);
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }

    private static final String CONVERSE_REPLY = """
            {"output":{"message":{"role":"assistant","content":[{"text":"Hello from Converse"}]}},
             "stopReason":"end_turn","usage":{"inputTokens":3,"outputTokens":3,"totalTokens":6}}
            """;

    private static final String GEMINI_REPLY = """
            {"candidates":[{"content":{"parts":[{"text":"Hello from Gemini"}],"role":"model"},"finishReason":"STOP","index":0}],
             "usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":2,"totalTokenCount":7}}
            """;

    private static final String CLAUDE_REPLY = """
            {"id":"msg_1","type":"message","role":"assistant","model":"m1",
             "content":[{"type":"text","text":"Hello from Claude"}],
             "stop_reason":"end_turn","usage":{"input_tokens":3,"output_tokens":3}}
            """;
}
