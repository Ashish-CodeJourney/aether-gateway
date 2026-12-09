package com.aether.gateway.providers.azure;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.ProviderAdapterContractTest;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class AzureOpenAiAdapterContractTest extends ProviderAdapterContractTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String API_VERSION = "2024-10-21";
    private static final String WEATHER_TOOL = """
            {"type":"function","function":{"name":"get_weather","parameters":{"type":"object","properties":{"city":{"type":"string"}}}}}""";

    @Override
    protected ProviderAdapter createAdapter(String baseUrl) {
        return new AzureOpenAiAdapter(
                new AzureOpenAiSettings("azure-test", baseUrl, API_VERSION, Map.of("test-model", "prod-gpt")),
                AzureCredential.apiKey("azure-key"), RestClient.builder(), WebClient.builder());
    }

    @Override
    protected MockResponse successResponse() {
        return jsonResponse(200, """
                {"id":"chatcmpl-az","object":"chat.completion","created":1700000000,"model":"gpt-4o",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"Hello from Azure"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":5,"completion_tokens":3,"total_tokens":8}}
                """);
    }

    @Override
    protected String expectedSuccessContent() {
        return "Hello from Azure";
    }

    @Override
    protected MockResponse rateLimitResponse() {
        return jsonResponse(429, """
                {"error":{"code":"429","message":"Requests to the ChatCompletions_Create Operation have exceeded the rate limit."}}
                """);
    }

    @Override
    protected MockResponse serverErrorResponse() {
        return jsonResponse(500, """
                {"error":{"code":"InternalServerError","message":"The server had an error."}}
                """);
    }

    @Override
    protected MockResponse streamingResponse() {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody("""
                data: {"id":"","object":"","created":0,"model":"","prompt_filter_results":[{"prompt_index":0,"content_filter_results":{}}],"choices":[]}

                data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"gpt-4o","choices":[{"index":0,"delta":{"content":"Hello "},"finish_reason":null}]}

                data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"gpt-4o","choices":[{"index":0,"delta":{"content":"Azure"},"finish_reason":"stop"}]}

                data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"gpt-4o","choices":[],"usage":{"prompt_tokens":5,"completion_tokens":2,"total_tokens":7}}

                data: [DONE]

                """);
    }

    @Override
    protected String expectedStreamedContent() {
        return "Hello Azure";
    }

    @Override
    protected Usage expectedStreamedUsage() {
        return Usage.of(5, 2);
    }

    @Override
    protected List<Attachment> refusedAttachments() {
        return List.of(Attachment.fromUrl(Attachment.Kind.DOCUMENT, "https://example.com/a.pdf"));
    }

    private static ChatCompletionRequest plain(String model, boolean stream) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hi")), stream);
    }

    private RecordedRequest recorded() throws InterruptedException {
        return server.takeRequest(5, TimeUnit.SECONDS);
    }

    private static JsonNode body(RecordedRequest request) {
        return JSON.readTree(request.getBody().readUtf8());
    }

    @Test
    void callsTheDeploymentMappedFromTheModelWithTheApiVersionAndApiKeyHeader() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(plain("test-model", false));

        RecordedRequest request = recorded();
        assertThat(request.getPath()).isEqualTo("/openai/deployments/prod-gpt/chat/completions?api-version=" + API_VERSION);
        assertThat(request.getHeader("api-key")).isEqualTo("azure-key");
        assertThat(request.getHeader("Authorization")).isNull();
        assertThat(body(request).get("model").asString()).isEqualTo("prod-gpt");
    }

    @Test
    void usesTheModelNameAsTheDeploymentWhenNoMappingIsConfigured() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(plain("gpt-4o-mini", false));

        assertThat(recorded().getPath()).isEqualTo("/openai/deployments/gpt-4o-mini/chat/completions?api-version=" + API_VERSION);
    }

    @Test
    void streamsFromTheDeploymentUrlWithTheApiKeyHeader() throws InterruptedException {
        server.enqueue(streamingResponse());

        JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(plain("test-model", true))).collectList().block();

        RecordedRequest request = recorded();
        assertThat(request.getPath()).isEqualTo("/openai/deployments/prod-gpt/chat/completions?api-version=" + API_VERSION);
        assertThat(request.getHeader("api-key")).isEqualTo("azure-key");
        assertThat(body(request).get("stream").asBoolean()).isTrue();
    }

    @Test
    void relaysToolDefinitionsAndReturnsToolCalls() throws InterruptedException {
        server.enqueue(jsonResponse(200, """
                {"id":"c1","object":"chat.completion","created":1,"model":"gpt-4o",
                 "choices":[{"index":0,"finish_reason":"tool_calls","message":{"role":"assistant","content":null,
                   "tool_calls":[{"id":"call_1","type":"function","function":{"name":"get_weather","arguments":"{\\"city\\":\\"Paris\\"}"}}]}}],
                 "usage":{"prompt_tokens":5,"completion_tokens":3,"total_tokens":8}}
                """));

        ProviderResponse response = adapter.invoke(new ChatCompletionRequest("test-model",
                List.of(new ChatMessage("user", "Weather in Paris?")), false, null, List.of(WEATHER_TOOL), "\"required\""));

        JsonNode sent = body(recorded());
        assertThat(sent.get("tools")).isEqualTo(JSON.readTree("[" + WEATHER_TOOL + "]"));
        assertThat(sent.get("tool_choice").asString()).isEqualTo("required");
        ToolCall call = ((ProviderResponse.Completion) response).response().choices().get(0).message().toolCalls().get(0);
        assertThat(call.functionName()).isEqualTo("get_weather");
        assertThat(call.argumentsJson()).isEqualTo("{\"city\":\"Paris\"}");
    }

    @Test
    void sendsStructuredOutputAndReasoningEffortInOpenAiForm() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(new ChatCompletionRequest("o3-mini", List.of(new ChatMessage("user", "think")), false, null, List.of(), null,
                ThinkingConfig.fromReasoningEffort("high").orElseThrow(), GenerationOptions.NONE,
                new ResponseFormat.JsonSchema("answer", "{\"type\":\"object\",\"properties\":{}}", true)));

        JsonNode sent = body(recorded());
        assertThat(sent.get("reasoning_effort").asString()).isEqualTo("high");
        assertThat(sent.get("response_format").get("type").asString()).isEqualTo("json_schema");
    }

    @Test
    void reportsCachedPromptTokens() {
        server.enqueue(jsonResponse(200, """
                {"id":"c1","object":"chat.completion","created":1,"model":"gpt-4o",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"Hi"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":1200,"completion_tokens":10,"total_tokens":1210,"prompt_tokens_details":{"cached_tokens":1024}}}
                """));

        Usage usage = ((ProviderResponse.Completion) adapter.invoke(plain("test-model", false))).response().usage();

        assertThat(usage.promptTokens()).isEqualTo(1200);
        assertThat(usage.cacheReadTokens()).isEqualTo(1024);
    }

    @Test
    void reportsCachedPromptTokensWhenStreaming() {
        server.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody("""
                data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"content":"Hi"},"finish_reason":"stop"}]}

                data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[],"usage":{"prompt_tokens":500,"completion_tokens":3,"total_tokens":503,"prompt_tokens_details":{"cached_tokens":400}}}

                data: [DONE]

                """));

        Usage usage = JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(plain("test-model", true))).collectList().block()
                .stream().map(ProviderResponse.StreamChunk::usage).filter(Objects::nonNull).reduce((a, b) -> b).orElseThrow();

        assertThat(usage.cacheReadTokens()).isEqualTo(400);
    }

    @Test
    void embedsThroughTheEmbeddingsDeployment() throws InterruptedException {
        server.enqueue(jsonResponse(200, """
                {"object":"list","model":"text-embedding-3-small",
                 "data":[{"object":"embedding","index":0,"embedding":[0.1,0.2]}],
                 "usage":{"prompt_tokens":2,"total_tokens":2}}
                """));

        EmbeddingOutcome outcome = adapter.embed(new EmbeddingRequest("text-embedding-3-small", List.of("hi"), null));

        assertThat(outcome).isInstanceOf(EmbeddingOutcome.Success.class);
        var response = ((EmbeddingOutcome.Success) outcome).response();
        assertThat(response.data().get(0).embedding()).hasSize(2);
        assertThat(response.promptTokens()).isEqualTo(2);
        RecordedRequest request = recorded();
        assertThat(request.getPath()).isEqualTo("/openai/deployments/text-embedding-3-small/embeddings?api-version=" + API_VERSION);
        assertThat(request.getHeader("api-key")).isEqualTo("azure-key");
    }

    @Test
    void reportsAnEmbeddingsRateLimitAsARetryableFailure() {
        server.enqueue(rateLimitResponse());

        EmbeddingOutcome outcome = adapter.embed(new EmbeddingRequest("text-embedding-3-small", List.of("hi"), null));

        assertThat(outcome).isInstanceOf(EmbeddingOutcome.Failure.class);
        assertThat(((EmbeddingOutcome.Failure) outcome).error().retryable()).isTrue();
    }

    @Test
    void offersNoBatchApi() {
        assertThat(adapter.batches()).isEmpty();
    }
}
