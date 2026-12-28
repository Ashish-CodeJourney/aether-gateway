package com.aether.gateway.providers.azure;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ProviderAdapter;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

class AzureOpenAiEntraAuthTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CHAT_REPLY = """
            {"id":"c1","object":"chat.completion","created":1,"model":"gpt-4o",
             "choices":[{"index":0,"message":{"role":"assistant","content":"Hello via Entra"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":5,"completion_tokens":3,"total_tokens":8}}
            """;
    private static final String TOOL_REPLY = """
            {"id":"c1","object":"chat.completion","created":1,"model":"gpt-4o",
             "choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
               "tool_calls":[{"id":"call_1","type":"function","function":{"name":"get_weather","arguments":"{}"}}]}}],
             "usage":{"prompt_tokens":5,"completion_tokens":3,"total_tokens":8}}
            """;
    private static final String STREAM_REPLY = """
            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"gpt-4o","choices":[{"index":0,"delta":{"content":"streamed"},"finish_reason":"stop"}]}

            data: [DONE]

            """;
    private static final String EMBEDDING_REPLY = """
            {"object":"list","model":"text-embedding-3-small","data":[{"object":"embedding","index":0,"embedding":[0.5]}],
             "usage":{"prompt_tokens":1,"total_tokens":1}}
            """;
    private static final String TOOL = """
            {"type":"function","function":{"name":"get_weather","parameters":{"type":"object","properties":{}}}}""";

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-01T00:00:00Z"));

        void advance(Duration duration) {
            now.updateAndGet(instant -> instant.plus(duration));
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    private static final class StubAzure extends Dispatcher {
        final List<RecordedRequest> tokenRequests = new CopyOnWriteArrayList<>();
        final List<RecordedRequest> modelRequests = new CopyOnWriteArrayList<>();
        private int issued;

        @Override
        public synchronized MockResponse dispatch(RecordedRequest request) {
            String path = request.getPath();
            if (path.contains("/oauth2/") || path.startsWith("/metadata/identity") || path.startsWith("/msi/token")) {
                tokenRequests.add(request);
                issued++;
                return json("{\"token_type\":\"Bearer\",\"expires_in\":\"3600\",\"access_token\":\"entra-token-" + issued + "\"}");
            }
            modelRequests.add(request);
            String body = request.getBody().clone().readUtf8();
            if (path.contains("/embeddings")) {
                return json(EMBEDDING_REPLY);
            }
            if (body.contains("\"stream\":true")) {
                return new MockResponse().setHeader("Content-Type", "text/event-stream").setBody(STREAM_REPLY);
            }
            return json(body.contains("get_weather") ? TOOL_REPLY : CHAT_REPLY);
        }

        private static MockResponse json(String body) {
            return new MockResponse().setHeader("Content-Type", "application/json").setBody(body);
        }
    }

    private static ProviderAdapter v1Adapter(MockWebServer server, Supplier<String> tokens) {
        return new AzureOpenAiAdapter(
                new AzureOpenAiSettings("azure-entra", server.url("/").toString(), null, Map.of("gpt-4o", "prod-4o")),
                AzureCredential.entra(tokens), RestClient.builder(), WebClient.builder());
    }

    private static ChatCompletionRequest chat(boolean stream) {
        return new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", "hi")), stream);
    }

    private static void exerciseChatStreamingToolsAndEmbeddings(ProviderAdapter adapter) {
        var completion = (ProviderResponse.Completion) adapter.invoke(chat(false));
        assertThat(completion.response().choices().get(0).message().content()).isEqualTo("Hello via Entra");

        String streamed = JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(chat(true)))
                .map(chunk -> chunk.deltaContent() == null ? "" : chunk.deltaContent())
                .reduce("", String::concat).block();
        assertThat(streamed).isEqualTo("streamed");

        var tools = (ProviderResponse.Completion) adapter.invoke(new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("user", "weather?")), false, null, List.of(TOOL), "\"auto\""));
        assertThat(tools.response().choices().get(0).message().toolCalls()).hasSize(1);

        assertThat(adapter.embed(new EmbeddingRequest("text-embedding-3-small", List.of("hi"), null)))
                .isInstanceOf(EmbeddingOutcome.Success.class);
    }

    @Test
    void clientCredentialsTokensAuthoriseChatStreamingToolsAndEmbeddingsOnTheV1Endpoint() throws IOException {
        try (var server = new MockWebServer()) {
            var stub = new StubAzure();
            server.setDispatcher(stub);
            server.start();
            Supplier<String> tokens = EntraTokens.clientCredentials(
                    server.url("/tenant-1/oauth2/v2.0/token").toString(), "client-1", "secret-1", new MutableClock(), RestClient.builder());

            exerciseChatStreamingToolsAndEmbeddings(v1Adapter(server, tokens));

            assertThat(stub.modelRequests).extracting(RecordedRequest::getPath).containsExactly(
                    "/openai/v1/chat/completions", "/openai/v1/chat/completions", "/openai/v1/chat/completions", "/openai/v1/embeddings");
            assertThat(stub.modelRequests).allSatisfy(request -> {
                assertThat(request.getHeader("Authorization")).isEqualTo("Bearer entra-token-1");
                assertThat(request.getHeader("api-key")).isNull();
            });
            assertThat(stub.tokenRequests).hasSize(1);
            String form = stub.tokenRequests.get(0).getBody().readUtf8();
            assertThat(form).contains("grant_type=client_credentials", "client_id=client-1", "client_secret=secret-1",
                    "scope=https%3A%2F%2Fcognitiveservices.azure.com%2F.default");
        }
    }

    @Test
    void theV1EndpointSendsTheDeploymentAsTheModel() throws IOException, InterruptedException {
        try (var server = new MockWebServer()) {
            server.setDispatcher(new StubAzure());
            server.start();

            v1Adapter(server, () -> "t").invoke(chat(false));

            RecordedRequest request = server.takeRequest();
            assertThat(JSON.readTree(request.getBody().readUtf8()).get("model").asString()).isEqualTo("prod-4o");
        }
    }

    @Test
    void managedIdentityTokensAuthoriseChatStreamingToolsAndEmbeddings() throws IOException {
        try (var server = new MockWebServer()) {
            var stub = new StubAzure();
            server.setDispatcher(stub);
            server.start();
            Supplier<String> tokens = EntraTokens.managedIdentity(
                    server.url("/metadata/identity/oauth2/token").toString(), null, null, new MutableClock(), RestClient.builder());

            exerciseChatStreamingToolsAndEmbeddings(v1Adapter(server, tokens));

            assertThat(stub.modelRequests).allSatisfy(request ->
                    assertThat(request.getHeader("Authorization")).isEqualTo("Bearer entra-token-1"));
            RecordedRequest tokenRequest = stub.tokenRequests.get(0);
            assertThat(stub.tokenRequests).hasSize(1);
            assertThat(tokenRequest.getMethod()).isEqualTo("GET");
            assertThat(tokenRequest.getHeader("Metadata")).isEqualTo("true");
            assertThat(tokenRequest.getPath()).contains("api-version=2018-02-01", "resource=https://cognitiveservices.azure.com");
        }
    }

    @Test
    void appServiceManagedIdentitySendsItsIdentityHeaderAndUserAssignedClientId() throws IOException {
        try (var server = new MockWebServer()) {
            var stub = new StubAzure();
            server.setDispatcher(stub);
            server.start();

            EntraTokens.managedIdentity(server.url("/msi/token").toString(), "identity-secret", "mi-client", new MutableClock(),
                    RestClient.builder()).get();

            RecordedRequest tokenRequest = stub.tokenRequests.get(0);
            assertThat(tokenRequest.getHeader("X-IDENTITY-HEADER")).isEqualTo("identity-secret");
            assertThat(tokenRequest.getPath()).contains("api-version=2019-08-01", "client_id=mi-client");
        }
    }

    @Test
    void aCachedTokenIsReusedUntilItNearsExpiryAndThenRefreshed() throws IOException {
        try (var server = new MockWebServer()) {
            var stub = new StubAzure();
            server.setDispatcher(stub);
            server.start();
            var clock = new MutableClock();
            Supplier<String> tokens = EntraTokens.clientCredentials(
                    server.url("/t/oauth2/v2.0/token").toString(), "c", "s", clock, RestClient.builder());

            assertThat(tokens.get()).isEqualTo("entra-token-1");
            clock.advance(Duration.ofMinutes(30));
            assertThat(tokens.get()).isEqualTo("entra-token-1");
            clock.advance(Duration.ofMinutes(30));
            assertThat(tokens.get()).isEqualTo("entra-token-2");
        }
    }

    @Test
    void aTokenFailureIsARetryableProviderErrorSoTheChainCanFailOver() {
        ProviderAdapter adapter = new AzureOpenAiAdapter(
                new AzureOpenAiSettings("azure-entra", "http://127.0.0.1:9", null, Map.of()),
                AzureCredential.entra(() -> {
                    throw new IllegalStateException("AZURE_CLIENT_SECRET is not set");
                }), RestClient.builder(), WebClient.builder());

        var error = (ProviderResponse.ProviderError) adapter.invoke(chat(false));

        assertThat(error.retryable()).isTrue();
        assertThat(error.message()).contains("AZURE_CLIENT_SECRET");
    }

    @Test
    void aTokenEndpointThatRefusesTheClientIsRefusedCredentialsAndItsWordsStayInside() throws IOException {
        var error = answeredByTheTokenEndpointWith(new MockResponse().setResponseCode(401).setBody("{\"error_description\":\"client secret-1 is wrong\"}"));

        assertThat(error.errorCode()).isEqualTo("provider_auth_failed");
        assertThat(error.httpStatus()).isEqualTo(401);
        assertThat(error.retryable()).isTrue();
        assertThat(error.message()).doesNotContain("secret-1");
    }

    @Test
    void aTokenEndpointThatIsDownIsAnUnavailableCredentialSourceAndNotRefusedCredentials() throws IOException {
        var error = answeredByTheTokenEndpointWith(new MockResponse().setResponseCode(503));

        assertThat(error.errorCode()).isEqualTo("provider_auth_unavailable");
        assertThat(error.httpStatus()).isEqualTo(502);
        assertThat(error.retryable()).isTrue();
    }

    private static ProviderResponse.ProviderError answeredByTheTokenEndpointWith(MockResponse response) throws IOException {
        try (var server = new MockWebServer()) {
            server.enqueue(response);
            Supplier<String> tokens = EntraTokens.clientCredentials(
                    server.url("/t/oauth2/v2.0/token").toString(), "c", "secret-1", new MutableClock(), RestClient.builder());
            var adapter = new AzureOpenAiAdapter(new AzureOpenAiSettings("azure-entra", server.url("/").toString(), null, Map.of()),
                    AzureCredential.entra(tokens), RestClient.builder(), WebClient.builder());
            return (ProviderResponse.ProviderError) adapter.invoke(chat(false));
        }
    }
}
