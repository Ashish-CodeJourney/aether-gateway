package com.aether.gateway.providers.vertex;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.ProviderAdapterContractTest;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class VertexGeminiAdapterContractTest extends ProviderAdapterContractTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String MODEL = "gemini-2.5-flash";
    private static final String MODEL_PATH = "/v1/projects/acme-prod/locations/us-central1/publishers/google/models/gemini-2.5-flash";
    private static final String WEATHER_TOOL = """
            {"type":"function","function":{"name":"get_weather","description":"Current weather","parameters":{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]}}}""";

    private final AtomicInteger tokenStatus = new AtomicInteger(200);
    private final MockWebServer tokenServer = startedTokenServer();

    private MockWebServer startedTokenServer() {
        try {
            var server = new MockWebServer();
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return new MockResponse().setResponseCode(tokenStatus.get()).setHeader("Content-Type", "application/json")
                            .setBody("{\"access_token\":\"ya29.vertex-token\",\"expires_in\":3599,\"token_type\":\"Bearer\"}");
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterEach
    void stopTokenServer() throws IOException {
        tokenServer.shutdown();
    }

    @Override
    protected ProviderAdapter createAdapter(String baseUrl) {
        var key = ServiceAccountKey.parse(ServiceAccountFixtures.json(tokenServer.url("/token").toString()));
        return new VertexAdapter(
                new VertexSettings("vertex-gemini", baseUrl, "acme-prod", "us-central1", 4096, VertexPublisher.GOOGLE),
                new ServiceAccountTokenSource(key, Clock.systemUTC(), RestClient.builder()),
                RestClient.builder(),
                WebClient.builder());
    }

    @Override
    protected MockResponse successResponse() {
        return jsonResponse(200, """
                {"candidates":[{"content":{"parts":[{"text":"Hello from Gemini on Vertex"}],"role":"model"},"finishReason":"STOP","index":0}],
                 "usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":2,"totalTokenCount":7}}
                """);
    }

    @Override
    protected String expectedSuccessContent() {
        return "Hello from Gemini on Vertex";
    }

    @Override
    protected MockResponse rateLimitResponse() {
        return jsonResponse(429, """
                {"error": {"code": 429, "message": "Quota exceeded", "status": "RESOURCE_EXHAUSTED"}}
                """);
    }

    @Override
    protected MockResponse serverErrorResponse() {
        return jsonResponse(503, """
                {"error": {"code": 503, "message": "The service is currently unavailable.", "status": "UNAVAILABLE"}}
                """);
    }

    @Override
    protected MockResponse streamingResponse() {
        return sseResponse("""
                data: {"candidates":[{"content":{"parts":[{"text":"Hello "}],"role":"model"},"index":0}]}

                data: {"candidates":[{"content":{"parts":[{"text":"from Gemini on Vertex"}],"role":"model"},"finishReason":"STOP","index":0}],"usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":2,"totalTokenCount":7}}

                """);
    }

    @Override
    protected String expectedStreamedContent() {
        return "Hello from Gemini on Vertex";
    }

    @Override
    protected Usage expectedStreamedUsage() {
        return Usage.of(5, 2);
    }

    private static MockResponse sseResponse(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody(body);
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest(MODEL, List.of(new ChatMessage("user", "hi")), stream);
    }

    private static ChatCompletionRequest toolRequest(boolean stream) {
        return new ChatCompletionRequest(MODEL, List.of(new ChatMessage("user", "Weather?")), stream, null, List.of(WEATHER_TOOL), null);
    }

    private RecordedRequest recorded() throws InterruptedException {
        return server.takeRequest(5, TimeUnit.SECONDS);
    }

    private List<ProviderResponse.StreamChunk> streamed(ChatCompletionRequest request) {
        return JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(request)).collectList().block(Duration.ofSeconds(10));
    }

    @Test
    void callsGenerateContentOnTheGooglePublisherModelWithABearerToken() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(request(false));

        RecordedRequest recorded = recorded();
        assertThat(recorded.getPath()).isEqualTo(MODEL_PATH + ":generateContent");
        assertThat(recorded.getHeader("Authorization")).isEqualTo("Bearer ya29.vertex-token");
        JsonNode body = JSON.readTree(recorded.getBody().readUtf8());
        assertThat(body.at("/contents/0/role").asString()).isEqualTo("user");
        assertThat(body.at("/contents/0/parts/0/text").asString()).isEqualTo("hi");
        assertThat(body.has("anthropic_version")).isFalse();
    }

    @Test
    void streamsFromStreamGenerateContentAsServerSentEvents() throws InterruptedException {
        server.enqueue(streamingResponse());

        streamed(request(true));

        RecordedRequest recorded = recorded();
        assertThat(recorded.getPath()).isEqualTo(MODEL_PATH + ":streamGenerateContent?alt=sse");
        assertThat(recorded.getHeader("Authorization")).isEqualTo("Bearer ya29.vertex-token");
    }

    @Test
    void sendsToolsAndReturnsFunctionCallsAsToolCalls() throws InterruptedException {
        server.enqueue(jsonResponse(200, """
                {"candidates":[{"content":{"role":"model","parts":[{"functionCall":{"name":"get_weather","args":{"city":"Paris"}}}]},
                  "finishReason":"STOP","index":0}],
                 "usageMetadata":{"promptTokenCount":30,"candidatesTokenCount":12,"totalTokenCount":42}}
                """));

        var result = (ProviderResponse.Completion) adapter.invoke(toolRequest(false));

        assertThat(JSON.readTree(recorded().getBody().readUtf8()).at("/tools/0/functionDeclarations/0/name").asString())
                .isEqualTo("get_weather");
        var choice = result.response().choices().getFirst();
        assertThat(choice.finishReason()).isEqualTo("tool_calls");
        assertThat(choice.message().toolCalls())
                .containsExactly(new ToolCall("call_0_get_weather", "function", "get_weather", "{\"city\":\"Paris\"}"));
    }

    @Test
    void streamsFunctionCallsAsToolCallDeltas() {
        server.enqueue(sseResponse("""
                data: {"candidates":[{"content":{"parts":[{"functionCall":{"name":"get_weather","args":{"city":"Paris"}}}],"role":"model"},"finishReason":"STOP","index":0}]}

                """));

        var chunks = streamed(toolRequest(true));

        assertThat(chunks).flatExtracting(ProviderResponse.StreamChunk::toolCallDeltas)
                .containsExactly(new ToolCallDelta(0, "call_0_get_weather", "get_weather", "{\"city\":\"Paris\"}"));
        assertThat(chunks.getLast().finishReason()).isEqualTo("tool_calls");
    }

    @Test
    void forwardsReasoningSamplingAndStructuredOutputInGenerationConfig() throws InterruptedException {
        server.enqueue(successResponse());
        var request = new ChatCompletionRequest(MODEL, List.of(new ChatMessage("user", "hi")), false, 0.2, List.of(), null,
                new ThinkingConfig(1024), GenerationOptions.NONE,
                new ResponseFormat.JsonSchema("answer", """
                        {"type":"object","properties":{"a":{"type":"string"}}}""", true));

        adapter.invoke(request);

        JsonNode config = JSON.readTree(recorded().getBody().readUtf8()).get("generationConfig");
        assertThat(config.get("temperature").asDouble()).isEqualTo(0.2);
        assertThat(config.at("/thinkingConfig/thinkingBudget").asInt()).isEqualTo(1024);
        assertThat(config.get("responseMimeType").asString()).isEqualTo("application/json");
        assertThat(config.at("/responseSchema/type").asString()).isEqualToIgnoringCase("object");
    }

    @Test
    void returnsThoughtsAsReasoningAndCachedTokensAsCacheReads() {
        server.enqueue(jsonResponse(200, """
                {"candidates":[{"content":{"parts":[{"text":"Hmm.","thought":true},{"text":"Answer"}],"role":"model"},"finishReason":"STOP","index":0}],
                 "usageMetadata":{"promptTokenCount":1000,"candidatesTokenCount":10,"cachedContentTokenCount":750,"thoughtsTokenCount":5,"totalTokenCount":1015}}
                """));

        var response = ((ProviderResponse.Completion) adapter.invoke(request(false))).response();

        assertThat(response.choices().getFirst().message().reasoningContent()).isEqualTo("Hmm.");
        assertThat(response.usage().cacheReadTokens()).isEqualTo(750);
        assertThat(response.usage().completionTokens()).isEqualTo(15);
    }

    @Test
    void rejectsAnUnmatchedToolResultAsAClientErrorWithoutCallingVertex() {
        var request = new ChatCompletionRequest(MODEL, List.of(
                new ChatMessage("user", "hi"), new ChatMessage("tool", "18C", List.of(), "call_unknown")), false);

        var error = (ProviderResponse.ProviderError) adapter.invoke(request);
        var streamError = (ProviderStreamException) JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(request))
                .then().map(ignored -> (Throwable) new AssertionError("no error")).onErrorResume(Mono::just)
                .block(Duration.ofSeconds(10));

        assertThat(error.httpStatus()).isEqualTo(400);
        assertThat(error.errorCode()).isEqualTo("invalid_request");
        assertThat(streamError.httpStatus()).isEqualTo(400);
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void reportsARejectedServiceAccountAsRefusedCredentialsSoTheChainMovesOnWithoutCallingVertex() {
        tokenStatus.set(400);

        var result = (ProviderResponse.ProviderError) adapter.invoke(request(false));

        assertThat(result.httpStatus()).isEqualTo(401);
        assertThat(result.retryable()).isTrue();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void readsThePublisherNameDefaultingToAnthropic() {
        assertThat(VertexPublisher.fromName(null)).isEqualTo(VertexPublisher.ANTHROPIC);
        assertThat(VertexPublisher.fromName("anthropic")).isEqualTo(VertexPublisher.ANTHROPIC);
        assertThat(VertexPublisher.fromName("google")).isEqualTo(VertexPublisher.GOOGLE);
    }

    @Test
    void keepsAnthropicSettingsOnTheAnthropicPublisherPath() {
        var settings = new VertexSettings("v", "https://x/", "p", "r", 1);

        assertThat(settings.publisher()).isEqualTo(VertexPublisher.ANTHROPIC);
        assertThat(settings.modelUri("claude", "rawPredict").toString())
                .isEqualTo("https://x/v1/projects/p/locations/r/publishers/anthropic/models/claude:rawPredict");
    }

    @Test
    void countsInputTokensWithCountTokensOnTheGooglePublisherModel() throws InterruptedException {
        server.enqueue(jsonResponse(200, "{\"totalTokens\": 17, \"totalBillableCharacters\": 40}"));

        var count = adapter.countInputTokens(request(false));

        assertThat(count).hasValue(17);
        RecordedRequest recorded = recorded();
        assertThat(recorded.getPath()).isEqualTo(MODEL_PATH + ":countTokens");
        assertThat(recorded.getHeader("Authorization")).isEqualTo("Bearer ya29.vertex-token");
        assertThat(JSON.readTree(recorded.getBody().readUtf8()).at("/contents/0/parts/0/text").asString()).isEqualTo("hi");
    }

    @Override
    protected List<Attachment> refusedAttachments() {
        return List.of(Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.png"));
    }
}
