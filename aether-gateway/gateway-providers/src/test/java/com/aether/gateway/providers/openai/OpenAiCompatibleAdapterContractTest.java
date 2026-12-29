package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.providers.ProviderAdapterContractTest;
import okhttp3.mockwebserver.MockResponse;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class OpenAiCompatibleAdapterContractTest extends ProviderAdapterContractTest {

    @Override
    protected ProviderAdapter createAdapter(String baseUrl) {
        return new OpenAiCompatibleAdapter(
                "openai-compatible-test", baseUrl, "test-api-key", RestClient.builder(), WebClient.builder());
    }

    @Override
    protected MockResponse successResponse() {
        return jsonResponse(200, """
                {
                  "id": "chatcmpl-abc123",
                  "object": "chat.completion",
                  "created": 1700000000,
                  "model": "test-model",
                  "choices": [
                    {"index": 0, "message": {"role": "assistant", "content": "Hello there"}, "finish_reason": "stop"}
                  ],
                  "usage": {"prompt_tokens": 5, "completion_tokens": 2, "total_tokens": 7}
                }
                """);
    }

    @Override
    protected String expectedSuccessContent() {
        return "Hello there";
    }

    @Override
    protected MockResponse rateLimitResponse() {
        return jsonResponse(429, """
                {"error": {"message": "Rate limit reached", "type": "rate_limit_error"}}
                """);
    }

    @Override
    protected MockResponse serverErrorResponse() {
        return jsonResponse(500, """
                {"error": {"message": "Internal server error", "type": "server_error"}}
                """);
    }

    @Override
    protected MockResponse streamingResponse() {
        String body = """
                data:{"id":"chatcmpl-1","object":"chat.completion.chunk","created":1700000000,"model":"test-model","choices":[{"index":0,"delta":{"content":"Hello "},"finish_reason":null}]}

                data:{"id":"chatcmpl-1","object":"chat.completion.chunk","created":1700000000,"model":"test-model","choices":[{"index":0,"delta":{"content":"there"},"finish_reason":null}]}

                data:{"id":"chatcmpl-1","object":"chat.completion.chunk","created":1700000000,"model":"test-model","choices":[{"index":0,"delta":{"content":""},"finish_reason":"stop"}]}

                data:{"id":"chatcmpl-1","object":"chat.completion.chunk","created":1700000000,"model":"test-model","choices":[],"usage":{"prompt_tokens":5,"completion_tokens":2,"total_tokens":7}}

                data:[DONE]

                """;
        return new MockResponse()
                .setResponseCode(200)
                .setBody(body)
                .setHeader("Content-Type", "text/event-stream");
    }

    @Override
    protected String expectedStreamedContent() {
        return "Hello there";
    }

    @Override
    protected Usage expectedStreamedUsage() {
        return Usage.of(5, 2);
    }

    @Test
    void attachesABearerAuthorizationHeaderWhenAnApiKeyIsConfigured() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(new com.aether.gateway.core.domain.ChatCompletionRequest(
                "test-model",
                java.util.List.of(new com.aether.gateway.core.domain.ChatMessage("user", "hi")),
                false));

        var recorded = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(recorded.getHeader("Authorization")).isEqualTo("Bearer test-api-key");
    }

    @Test
    void omitsTheAuthorizationHeaderWhenNoApiKeyIsConfigured() throws InterruptedException {
        ProviderAdapter noKeyAdapter = new OpenAiCompatibleAdapter(
                "openai-compatible-test", server.url("/").toString(), null, RestClient.builder(), WebClient.builder());
        server.enqueue(successResponse());

        noKeyAdapter.invoke(new com.aether.gateway.core.domain.ChatCompletionRequest(
                "test-model",
                java.util.List.of(new com.aether.gateway.core.domain.ChatMessage("user", "hi")),
                false));

        var recorded = server.takeRequest(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(recorded.getHeader("Authorization")).isNull();
    }

    private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();

    private static final String WEATHER_TOOL = """
            {"type":"function","function":{"name":"get_weather","description":"Current weather","parameters":{"type":"object","properties":{"city":{"type":"string"}},"required":["city"]},"strict":true}}""";

    private static ChatCompletionRequest toolConversation(boolean stream) {
        var call = new ToolCall("call_1", "function", "get_weather", "{\"city\":\"Paris\"}");
        return new ChatCompletionRequest("test-model", List.of(
                new ChatMessage("user", "Weather in Paris?"),
                new ChatMessage("assistant", "", List.of(call), null),
                new ChatMessage("tool", "18C and sunny", List.of(), "call_1")),
                stream, null, List.of(WEATHER_TOOL), "{\"type\":\"function\",\"function\":{\"name\":\"get_weather\"}}");
    }

    private tools.jackson.databind.JsonNode sentBody() throws InterruptedException {
        return JSON.readTree(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8());
    }

    @Test
    void passesToolDefinitionsAndToolChoiceThroughVerbatim() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(toolConversation(false));

        var body = sentBody();
        assertThat(body.get("tools")).isEqualTo(JSON.readTree("[" + WEATHER_TOOL + "]"));
        assertThat(body.get("tool_choice")).isEqualTo(JSON.readTree("{\"type\":\"function\",\"function\":{\"name\":\"get_weather\"}}"));
    }

    @Test
    void sendsAssistantToolCallsWithNullContentAndToolResultsWithTheirCallId() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(toolConversation(false));

        var messages = sentBody().get("messages");
        assertThat(messages.get(1)).isEqualTo(JSON.readTree("""
                {"role":"assistant","content":null,"tool_calls":[{"id":"call_1","type":"function","function":{"name":"get_weather","arguments":"{\\"city\\":\\"Paris\\"}"}}]}
                """));
        assertThat(messages.get(2)).isEqualTo(JSON.readTree("""
                {"role":"tool","content":"18C and sunny","tool_call_id":"call_1"}
                """));
    }

    @Test
    void sendsNoToolFieldsForAPlainRequest() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(new ChatCompletionRequest("test-model", List.of(new ChatMessage("user", "hi")), false));

        var body = sentBody();
        assertThat(body.has("tools")).isFalse();
        assertThat(body.has("tool_choice")).isFalse();
        assertThat(body.get("messages").get(0)).isEqualTo(JSON.readTree("{\"role\":\"user\",\"content\":\"hi\"}"));
    }

    @Test
    void sendsTheReasoningEffortWhenReasoningIsRequested() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(new ChatCompletionRequest("o-model", List.of(new ChatMessage("user", "think")), false, null, List.of(), null,
                com.aether.gateway.core.domain.ThinkingConfig.fromReasoningEffort("high").orElseThrow()));

        assertThat(sentBody().get("reasoning_effort").asString()).isEqualTo("high");
    }

    @Test
    void sendsNoReasoningEffortWhenReasoningIsNotRequested() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(new ChatCompletionRequest("test-model", List.of(new ChatMessage("user", "hi")), false));

        assertThat(sentBody().has("reasoning_effort")).isFalse();
    }

    @Test
    void reportsCachedPromptTokensAsCacheReadsWithinThePromptTokens() {
        server.enqueue(jsonResponse(200, """
                {"id":"c1","object":"chat.completion","created":1,"model":"test-model",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"Hi"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":1000,"completion_tokens":10,"total_tokens":1010,
                          "prompt_tokens_details":{"cached_tokens":800}}}
                """));

        var usage = ((com.aether.gateway.core.domain.ProviderResponse.Completion) adapter.invoke(plainRequest(false))).response().usage();

        assertThat(usage.promptTokens()).isEqualTo(1000);
        assertThat(usage.cacheReadTokens()).isEqualTo(800);
        assertThat(usage.uncachedInputTokens()).isEqualTo(200);
        assertThat(usage.completionTokens()).isEqualTo(10);
    }

    @Test
    void reportsCachedPromptTokensFromTheFinalStreamedUsageChunk() {
        server.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody("""
                data:{"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"content":"Hi"},"finish_reason":"stop"}]}

                data:{"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[],"usage":{"prompt_tokens":500,"completion_tokens":3,"total_tokens":503,"prompt_tokens_details":{"cached_tokens":400}}}

                data:[DONE]

                """));

        var chunks = reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(plainRequest(true))).collectList().block();

        var usage = chunks.stream().map(com.aether.gateway.core.domain.ProviderResponse.StreamChunk::usage)
                .filter(java.util.Objects::nonNull).reduce((a, b) -> b).orElseThrow();
        assertThat(usage.promptTokens()).isEqualTo(500);
        assertThat(usage.cacheReadTokens()).isEqualTo(400);
    }

    private static ChatCompletionRequest sampled(com.aether.gateway.core.domain.ThinkingConfig thinking) {
        return new ChatCompletionRequest("test-model", List.of(new ChatMessage("user", "hi")), false, 0.3, List.of(), null, thinking,
                new com.aether.gateway.core.domain.GenerationOptions(256, List.of("END"), 0.9, 40, 7L));
    }

    @Test
    void forwardsTemperatureAndSamplingOptionsInOpenAiForm() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(sampled(null));

        var body = sentBody();
        assertThat(body.get("temperature").asDouble()).isEqualTo(0.3);
        assertThat(body.get("max_tokens").asInt()).isEqualTo(256);
        assertThat(body.get("stop")).isEqualTo(JSON.readTree("[\"END\"]"));
        assertThat(body.get("top_p").asDouble()).isEqualTo(0.9);
        assertThat(body.get("seed").asLong()).isEqualTo(7L);
        assertThat(body.has("top_k")).isFalse();
        assertThat(body.has("max_completion_tokens")).isFalse();
    }

    @Test
    void sendsMaxCompletionTokensInsteadOfMaxTokensForAReasoningRequest() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(sampled(com.aether.gateway.core.domain.ThinkingConfig.fromReasoningEffort("low").orElseThrow()));

        var body = sentBody();
        assertThat(body.get("max_completion_tokens").asInt()).isEqualTo(256);
        assertThat(body.has("max_tokens")).isFalse();
    }

    @Test
    void sendsNoSamplingFieldsWhenTheClientSetNone() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(new ChatCompletionRequest("test-model", List.of(new ChatMessage("user", "hi")), false));

        var body = sentBody();
        assertThat(body.has("temperature")).isFalse();
        assertThat(body.has("max_tokens")).isFalse();
        assertThat(body.has("stop")).isFalse();
        assertThat(body.has("top_p")).isFalse();
        assertThat(body.has("seed")).isFalse();
    }

    private static ChatCompletionRequest formatted(com.aether.gateway.core.domain.ResponseFormat format) {
        return new ChatCompletionRequest("test-model", List.of(new ChatMessage("user", "hi")), false, null, List.of(), null, null,
                com.aether.gateway.core.domain.GenerationOptions.NONE, format);
    }

    @Test
    void sendsAJsonSchemaResponseFormatInOpenAiShape() throws InterruptedException {
        server.enqueue(successResponse());

        adapter.invoke(formatted(new com.aether.gateway.core.domain.ResponseFormat.JsonSchema(
                "weather", "{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}}}", true)));

        assertThat(sentBody().get("response_format")).isEqualTo(JSON.readTree("""
                {"type":"json_schema","json_schema":{"name":"weather","strict":true,
                 "schema":{"type":"object","properties":{"city":{"type":"string"}}}}}
                """));
    }

    @Test
    void sendsJsonObjectModeAndNothingForPlainText() throws InterruptedException {
        server.enqueue(successResponse());
        server.enqueue(successResponse());

        adapter.invoke(formatted(new com.aether.gateway.core.domain.ResponseFormat.JsonObject()));
        assertThat(sentBody().get("response_format")).isEqualTo(JSON.readTree("{\"type\":\"json_object\"}"));

        adapter.invoke(formatted(com.aether.gateway.core.domain.ResponseFormat.TEXT));
        assertThat(sentBody().has("response_format")).isFalse();
    }

    @Test
    void returnsTheAssistantsToolCallsAndToolCallsFinishReason() {
        server.enqueue(jsonResponse(200, """
                {
                  "id": "chatcmpl-tool", "object": "chat.completion", "created": 1700000000, "model": "test-model",
                  "choices": [{
                    "index": 0,
                    "message": {
                      "role": "assistant", "content": null,
                      "tool_calls": [{"id": "call_abc", "type": "function", "function": {"name": "get_weather", "arguments": "{\\"city\\": \\"Paris\\"}"}}]
                    },
                    "finish_reason": "tool_calls"
                  }],
                  "usage": {"prompt_tokens": 50, "completion_tokens": 10, "total_tokens": 60}
                }
                """));

        var result = (ProviderResponse.Completion) adapter.invoke(toolConversation(false));

        var choice = result.response().choices().get(0);
        assertThat(choice.finishReason()).isEqualTo("tool_calls");
        assertThat(choice.message().content()).isEmpty();
        assertThat(choice.message().toolCalls())
                .containsExactly(new ToolCall("call_abc", "function", "get_weather", "{\"city\": \"Paris\"}"));
    }

    @Test
    void keepsParallelToolCallsApartWhenTheServerDoesNotNumberThem() {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("""
                        data:{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"id":"call_a","type":"function","function":{"name":"get_weather","arguments":"{\\"city\\":"}}]},"finish_reason":null}]}

                        data:{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"function":{"arguments":"\\"Paris\\"}"}}]},"finish_reason":null}]}

                        data:{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"id":"call_b","type":"function","function":{"name":"get_time","arguments":"{}"}}]},"finish_reason":null}]}

                        data:{"id":"c1","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

                        data:[DONE]

                        """));

        var chunks = reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(toolConversation(true)))
                .collectList()
                .block(java.time.Duration.ofSeconds(10));

        assertThat(chunks).flatExtracting(ProviderResponse.StreamChunk::toolCallDeltas).containsExactly(
                new ToolCallDelta(0, "call_a", "get_weather", "{\"city\":"), new ToolCallDelta(0, null, null, "\"Paris\"}"),
                new ToolCallDelta(1, "call_b", "get_time", "{}"));
    }

    @Test
    void aToolCallWhoseIdChangesWithEveryFragmentIsStillOneCall() {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("""
                        data:{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"r1","type":"function","function":{"name":"get_weather","arguments":""}}]},"finish_reason":null}]}

                        data:{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"r2","function":{"arguments":"{\\"x\\":"}}]},"finish_reason":null}]}

                        data:{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"r3","function":{"arguments":"1}"}}]},"finish_reason":null}]}

                        data:{"id":"c1","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

                        data:[DONE]

                        """));

        var chunks = reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(toolConversation(true)))
                .collectList()
                .block(java.time.Duration.ofSeconds(10));

        assertThat(chunks).flatExtracting(ProviderResponse.StreamChunk::toolCallDeltas).containsExactly(
                new ToolCallDelta(0, "r1", "get_weather", ""), new ToolCallDelta(0, "r2", null, "{\"x\":"),
                new ToolCallDelta(0, "r3", null, "1}"));
    }

    @Test
    void aToolCallThatRepeatsItsNameUnderAnotherIdWithEveryFragmentIsStillOneCall() {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("""
                        data:{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"r1","type":"function","function":{"name":"get_weather","arguments":""}}]},"finish_reason":null}]}

                        data:{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"r2","function":{"name":"get_weather","arguments":"{\\"x\\":"}}]},"finish_reason":null}]}

                        data:{"id":"c1","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"r3","function":{"name":"get_weather","arguments":"1}"}}]},"finish_reason":null}]}

                        data:{"id":"c1","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

                        data:[DONE]

                        """));

        var chunks = reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(toolConversation(true)))
                .collectList()
                .block(java.time.Duration.ofSeconds(10));

        assertThat(chunks).flatExtracting(ProviderResponse.StreamChunk::toolCallDeltas).containsExactly(
                new ToolCallDelta(0, "r1", "get_weather", ""), new ToolCallDelta(0, "r2", "get_weather", "{\"x\":"),
                new ToolCallDelta(0, "r3", "get_weather", "1}"));
    }

    @Test
    void relaysStreamedToolCallFragmentsAndTheFinishReason() {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "text/event-stream")
                .setBody("""
                        data:{"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"role":"assistant","content":null,"tool_calls":[{"index":0,"id":"call_abc","type":"function","function":{"name":"get_weather","arguments":""}}]},"finish_reason":null}]}

                        data:{"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"{\\"city\\":"}}]},"finish_reason":null}]}

                        data:{"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\\"Paris\\"}"}}]},"finish_reason":null}]}

                        data:{"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}]}

                        data:[DONE]

                        """));

        var chunks = reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(toolConversation(true)))
                .collectList()
                .block(java.time.Duration.ofSeconds(10));

        assertThat(chunks).hasSize(4);
        assertThat(chunks.get(0).toolCallDeltas()).containsExactly(new ToolCallDelta(0, "call_abc", "get_weather", ""));
        assertThat(chunks.get(1).toolCallDeltas()).containsExactly(new ToolCallDelta(0, null, null, "{\"city\":"));
        assertThat(chunks.get(2).toolCallDeltas()).containsExactly(new ToolCallDelta(0, null, null, "\"Paris\"}"));
        assertThat(chunks.get(3).last()).isTrue();
        assertThat(chunks.get(3).finishReason()).isEqualTo("tool_calls");
    }

    @Test
    void sendsTheSameSnakeCaseToolFieldsOnTheStreamingPath() throws InterruptedException {
        server.enqueue(streamingResponse());

        reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(toolConversation(true)))
                .collectList()
                .block(java.time.Duration.ofSeconds(10));

        var body = sentBody();
        assertThat(body.get("stream").asBoolean()).isTrue();
        assertThat(body.has("tool_choice")).isTrue();
        assertThat(body.get("messages").get(1).has("tool_calls")).isTrue();
        assertThat(body.get("messages").get(2).get("tool_call_id").asString()).isEqualTo("call_1");
    }

    private static ChatCompletionRequest plainRequest(boolean stream) {
        return new ChatCompletionRequest("test-model", List.of(new ChatMessage("user", "hi")), stream);
    }

    @Test
    void asksForUsageOnStreamingRequestsButNotOnPlainOnes() throws InterruptedException {
        server.enqueue(successResponse());
        server.enqueue(streamingResponse());

        adapter.invoke(plainRequest(false));
        reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(plainRequest(true)))
                .collectList()
                .block(java.time.Duration.ofSeconds(10));

        assertThat(sentBody().has("stream_options")).isFalse();
        assertThat(sentBody().get("stream_options")).isEqualTo(JSON.readTree("{\"include_usage\":true}"));
    }

    @Test
    void endsAStreamWithoutAUsageChunkOnItsFinishChunkWithNoUsage() {
        // Some OpenAI-compatible servers ignore stream_options entirely.
        server.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody("""
                data:{"id":"c","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"content":"Hi"},"finish_reason":null}]}

                data:{"id":"c","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"content":"!"},"finish_reason":"length"}]}

                data:[DONE]

                """));

        var chunks = reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(plainRequest(true)))
                .collectList()
                .block(java.time.Duration.ofSeconds(10));

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(1).deltaContent()).isEqualTo("!");
        assertThat(chunks.get(1).last()).isTrue();
        assertThat(chunks.get(1).finishReason()).isEqualTo("length");
        assertThat(chunks.get(1).usage()).isNull();
    }

    @Test
    void attachesUsageReportedOnTheFinishChunkItself() {
        server.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody("""
                data:{"id":"c","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"content":"Hi"},"finish_reason":null}]}

                data:{"id":"c","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":9,"completion_tokens":1,"total_tokens":10}}

                data:[DONE]

                """));

        var chunks = reactor.adapter.JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(plainRequest(true)))
                .collectList()
                .block(java.time.Duration.ofSeconds(10));

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(1).last()).isTrue();
        assertThat(chunks.get(1).usage()).isEqualTo(Usage.of(9, 1));
    }

    @Override
    protected List<Attachment> refusedAttachments() {
        return List.of(Attachment.fromUrl(Attachment.Kind.DOCUMENT, "https://example.com/report.pdf"));
    }

    @Test
    void sendsImagesAsImageUrlPartsAndInlineDocumentsAsFileParts() throws InterruptedException {
        server.enqueue(successResponse());
        var pdf = Attachment.inline(Attachment.Kind.DOCUMENT, "application/pdf", "JVBERi0xLjQ=");

        adapter.invoke(new ChatCompletionRequest("gpt-4o",
                List.of(new ChatMessage("user", "describe").withAttachments(List.of(INLINE_PNG, pdf))), false));

        var content = tools.jackson.databind.json.JsonMapper.builder().build()
                .readTree(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8())
                .path("messages").get(0).path("content");
        assertThat(content.get(0).path("type").asString()).isEqualTo("image_url");
        assertThat(content.get(0).path("image_url").path("url").asString()).isEqualTo(INLINE_PNG.toDataUrl());
        assertThat(content.get(1).path("type").asString()).isEqualTo("file");
        assertThat(content.get(1).path("file").path("file_data").asString()).isEqualTo("data:application/pdf;base64,JVBERi0xLjQ=");
        assertThat(content.get(2).path("text").asString()).isEqualTo("describe");
    }
}
