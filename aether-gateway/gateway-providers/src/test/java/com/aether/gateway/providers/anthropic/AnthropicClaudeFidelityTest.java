package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class AnthropicClaudeFidelityTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private MockWebServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void stopServer() throws IOException {
        server.shutdown();
    }

    private AnthropicAdapter adapter() {
        return new AnthropicAdapter("anthropic-test", server.url("/v1").toString(), "key", 4096, RestClient.builder(), WebClient.builder());
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }

    private static MockResponse sse(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "text/event-stream").setBody(body);
    }

    private static ChatCompletionRequest request(ChatMessage... messages) {
        return new ChatCompletionRequest("claude-sonnet-4-5", List.of(messages), false);
    }

    private ProviderResponse.Completion invoke(AnthropicAdapter adapter, ChatCompletionRequest request) {
        return (ProviderResponse.Completion) adapter.invoke(request);
    }

    private List<ProviderResponse.StreamChunk> stream(AnthropicAdapter adapter, ChatCompletionRequest request) {
        return JdkFlowAdapter.flowPublisherToFlux(adapter.invokeStreaming(request)).collectList().block(Duration.ofSeconds(10));
    }

    private JsonNode sentBody() throws InterruptedException {
        return JSON.readTree(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8());
    }

    @Test
    void reportsCacheWriteAndReadTokensAsPartOfPromptTokens() {
        server.enqueue(json("""
                {"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-4-5",
                 "content":[{"type":"text","text":"hi"}],"stop_reason":"end_turn",
                 "usage":{"input_tokens":10,"output_tokens":4,"cache_creation_input_tokens":200,"cache_read_input_tokens":3000}}
                """));

        var usage = invoke(adapter(), request(new ChatMessage("user", "hi"))).response().usage();

        assertThat(usage).isEqualTo(Usage.withCache(10, 4, 200, 3000));
    }

    @Test
    void reportsStreamedCacheTokensFromMessageStart() {
        server.enqueue(sse("""
                event: message_start
                data: {"type":"message_start","message":{"id":"msg_01","usage":{"input_tokens":10,"output_tokens":1,"cache_creation_input_tokens":200,"cache_read_input_tokens":3000}}}

                event: message_delta
                data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":4}}

                event: message_stop
                data: {"type":"message_stop"}

                """));

        var chunks = stream(adapter(), request(new ChatMessage("user", "hi")));

        assertThat(chunks.getLast().usage()).isEqualTo(Usage.withCache(10, 4, 200, 3000));
    }

    private static final String TEXT_RESPONSE = """
            {"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-4-5",
             "content":[{"type":"text","text":"ok"}],"stop_reason":"end_turn","usage":{"input_tokens":1,"output_tokens":1}}
            """;

    @Test
    void sendsACacheMarkedSystemPromptAsATextBlockCarryingCacheControl() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(request(
                new ChatMessage("system", "You are terse.").withCacheControl(new CacheControl("ephemeral", "1h")),
                new ChatMessage("user", "hi")));

        assertThat(sentBody().get("system")).isEqualTo(JSON.readTree("""
                [{"type":"text","text":"You are terse.","cache_control":{"type":"ephemeral","ttl":"1h"}}]"""));
    }

    @Test
    void keepsAnUnmarkedSystemPromptAsAPlainString() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(request(new ChatMessage("system", "You are terse."), new ChatMessage("user", "hi")));

        assertThat(sentBody().get("system").asString()).isEqualTo("You are terse.");
    }

    @Test
    void sendsACacheMarkedUserTurnAsATextBlockCarryingCacheControl() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(request(new ChatMessage("user", "a long document").withCacheControl(CacheControl.EPHEMERAL)));

        assertThat(sentBody().get("messages").get(0)).isEqualTo(JSON.readTree("""
                {"role":"user","content":[{"type":"text","text":"a long document","cache_control":{"type":"ephemeral"}}]}"""));
    }

    @Test
    void marksTheLastBlockOfACacheMarkedToolTurn() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(request(
                new ChatMessage("user", "weather?"),
                new ChatMessage("assistant", "", List.of(new ToolCall("toolu_1", "function", "get_weather", "{}")), null),
                new ChatMessage("tool", "sunny", List.of(), "toolu_1").withCacheControl(CacheControl.EPHEMERAL)));

        JsonNode messages = sentBody().get("messages");
        assertThat(messages.get(2).get("content").get(0).get("cache_control")).isEqualTo(JSON.readTree("{\"type\":\"ephemeral\"}"));
        assertThat(messages.get(1).get("content").get(0).has("cache_control")).isFalse();
    }

    @Test
    void marksOnlyTheLastBlockOfACacheMarkedAssistantTurn() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(request(
                new ChatMessage("user", "weather?"),
                new ChatMessage("assistant", "Checking.", List.of(new ToolCall("toolu_1", "function", "get_weather", "{}")), null)
                        .withCacheControl(CacheControl.EPHEMERAL),
                new ChatMessage("tool", "sunny", List.of(), "toolu_1")));

        JsonNode content = sentBody().get("messages").get(1).get("content");
        assertThat(content.get(0).has("cache_control")).isFalse();
        assertThat(content.get(1).get("cache_control")).isEqualTo(JSON.readTree("{\"type\":\"ephemeral\"}"));
    }

    @Test
    void passesAToolDefinitionsCacheControlThrough() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));
        String tool = """
                {"type":"function","function":{"name":"get_time"},"cache_control":{"type":"ephemeral"}}""";

        adapter().invoke(new ChatCompletionRequest("claude-sonnet-4-5", List.of(new ChatMessage("user", "hi")), false, null, List.of(tool)));

        assertThat(sentBody().get("tools").get(0).get("cache_control")).isEqualTo(JSON.readTree("{\"type\":\"ephemeral\"}"));
    }

    private AnthropicAdapter autoCachingAdapter(int minChars) {
        return new AnthropicAdapter(
                "anthropic-test", server.url("/v1").toString(), "key", 4096, minChars, RestClient.builder(), WebClient.builder());
    }

    @Test
    void autoInsertsACacheBreakpointOnASystemPromptAtLeastTheConfiguredLength() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        autoCachingAdapter(10).invoke(request(new ChatMessage("system", "0123456789"), new ChatMessage("user", "hi")));

        assertThat(sentBody().get("system").get(0).get("cache_control")).isEqualTo(JSON.readTree("{\"type\":\"ephemeral\"}"));
    }

    @Test
    void leavesASystemPromptShorterThanTheThresholdUnmarked() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        autoCachingAdapter(11).invoke(request(new ChatMessage("system", "0123456789"), new ChatMessage("user", "hi")));

        assertThat(sentBody().get("system").isString()).isTrue();
    }

    @Test
    void autoCachingIsOffWhenTheThresholdIsZero() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        autoCachingAdapter(0).invoke(request(new ChatMessage("system", "0123456789"), new ChatMessage("user", "hi")));

        assertThat(sentBody().get("system").isString()).isTrue();
    }

    private static ChatCompletionRequest thinkingRequest(int budget, ChatMessage... messages) {
        return new ChatCompletionRequest("claude-sonnet-4-5", List.of(messages), false, null, null, null, new ThinkingConfig(budget));
    }

    @Test
    void sendsAThinkingBudgetAndRaisesMaxTokensAboveIt() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(thinkingRequest(2048, new ChatMessage("user", "think")));

        JsonNode body = sentBody();
        assertThat(body.get("thinking")).isEqualTo(JSON.readTree("{\"type\":\"enabled\",\"budget_tokens\":2048}"));
        assertThat(body.get("max_tokens").asInt()).isEqualTo(4096 + 2048);
    }

    @Test
    void sendsNoThinkingFieldWithoutABudget() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(request(new ChatMessage("user", "hi")));

        JsonNode body = sentBody();
        assertThat(body.has("thinking")).isFalse();
        assertThat(body.get("max_tokens").asInt()).isEqualTo(4096);
    }

    @Test
    void returnsThinkingAndRedactedThinkingBlocksWithTheirSignatures() {
        server.enqueue(json("""
                {"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-4-5",
                 "content":[
                   {"type":"thinking","thinking":"Let me ","signature":"sig-1"},
                   {"type":"redacted_thinking","data":"opaque"},
                   {"type":"thinking","thinking":"see.","signature":"sig-2"},
                   {"type":"text","text":"42"}],
                 "stop_reason":"end_turn","usage":{"input_tokens":3,"output_tokens":50}}
                """));

        var message = invoke(adapter(), thinkingRequest(2048, new ChatMessage("user", "q"))).response().choices().getFirst().message();

        assertThat(message.content()).isEqualTo("42");
        assertThat(message.reasoningContent()).isEqualTo("Let me see.");
        assertThat(message.thinkingBlocks()).containsExactly(
                ThinkingBlock.thinking("Let me ", "sig-1"), ThinkingBlock.redacted("opaque"), ThinkingBlock.thinking("see.", "sig-2"));
    }

    @Test
    void replaysAnAssistantTurnsThinkingBlocksAheadOfItsToolUse() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));
        var assistant = new ChatMessage(
                "assistant", "", List.of(new ToolCall("toolu_1", "function", "get_weather", "{}")), null, null,
                List.of(ThinkingBlock.thinking("need weather", "sig-1"), ThinkingBlock.redacted("opaque")));

        adapter().invoke(thinkingRequest(2048,
                new ChatMessage("user", "weather?"), assistant, new ChatMessage("tool", "sunny", List.of(), "toolu_1")));

        assertThat(sentBody().get("messages").get(1).get("content")).isEqualTo(JSON.readTree("""
                [{"type":"thinking","thinking":"need weather","signature":"sig-1"},
                 {"type":"redacted_thinking","data":"opaque"},
                 {"type":"tool_use","id":"toolu_1","name":"get_weather","input":{}}]"""));
    }

    @Test
    void dropsUnsignedThinkingFromAnotherProviderWhenReplayingAnAssistantTurn() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));
        var assistant = new ChatMessage(
                "assistant", "", List.of(new ToolCall("toolu_1", "function", "get_weather", "{}")), null, null,
                List.of(ThinkingBlock.thinking("a Gemini thought", null)));

        adapter().invoke(thinkingRequest(2048,
                new ChatMessage("user", "weather?"), assistant, new ChatMessage("tool", "sunny", List.of(), "toolu_1")));

        assertThat(sentBody().get("messages").get(1).get("content")).isEqualTo(JSON.readTree("""
                [{"type":"tool_use","id":"toolu_1","name":"get_weather","input":{}}]"""));
    }

    private static ChatCompletionRequest sampled(com.aether.gateway.core.domain.ThinkingConfig thinking) {
        return new ChatCompletionRequest("claude-opus-4-1", List.of(new ChatMessage("user", "hi")), false, 0.3, List.of(), null, thinking,
                new com.aether.gateway.core.domain.GenerationOptions(256, List.of("END"), 0.9, 40, 7L));
    }

    @Test
    void forwardsTheClientsMaxTokensTemperatureAndSamplingOptions() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(sampled(null));

        var body = sentBody();
        assertThat(body.get("max_tokens").asInt()).isEqualTo(256);
        assertThat(body.get("temperature").asDouble()).isEqualTo(0.3);
        assertThat(body.get("stop_sequences")).isEqualTo(JSON.readTree("[\"END\"]"));
        assertThat(body.get("top_p").asDouble()).isEqualTo(0.9);
        assertThat(body.get("top_k").asInt()).isEqualTo(40);
        assertThat(body.has("seed")).isFalse();
    }

    @Test
    void withThinkingTheBudgetIsAddedToMaxTokensAndTemperatureAndTopKAreLeftOut() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(sampled(new com.aether.gateway.core.domain.ThinkingConfig(2048)));

        var body = sentBody();
        assertThat(body.get("max_tokens").asInt()).isEqualTo(256 + 2048);
        assertThat(body.has("temperature")).isFalse();
        assertThat(body.has("top_k")).isFalse();
        assertThat(body.get("stop_sequences")).isEqualTo(JSON.readTree("[\"END\"]"));
    }

    private static final String WEATHER_SCHEMA = "{\"type\":\"object\",\"properties\":{\"city\":{\"type\":\"string\"}},\"required\":[\"city\"]}";

    private static ChatCompletionRequest formatted(com.aether.gateway.core.domain.ResponseFormat format, List<String> tools,
                                                   com.aether.gateway.core.domain.ThinkingConfig thinking, boolean stream) {
        return new ChatCompletionRequest("claude-x", List.of(new ChatMessage("user", "weather in Paris as JSON")), stream, null, tools,
                null, thinking, com.aether.gateway.core.domain.GenerationOptions.NONE, format);
    }

    private static final com.aether.gateway.core.domain.ResponseFormat WEATHER =
            new com.aether.gateway.core.domain.ResponseFormat.JsonSchema("weather", WEATHER_SCHEMA, true);

    @Test
    void asksForAJsonSchemaByForcingAnOutputToolWithThatSchema() throws InterruptedException {
        server.enqueue(json(TEXT_RESPONSE));

        adapter().invoke(formatted(WEATHER, List.of(), null, false));

        var body = sentBody();
        assertThat(body.at("/tools/0/name").asString()).isEqualTo("aether_json_output");
        assertThat(body.at("/tools/0/input_schema")).isEqualTo(JSON.readTree(WEATHER_SCHEMA));
        assertThat(body.get("tool_choice")).isEqualTo(JSON.readTree("{\"type\":\"tool\",\"name\":\"aether_json_output\"}"));
    }

    @Test
    void returnsTheOutputToolsInputAsTheMessageTextWithAStopFinish() {
        server.enqueue(json("""
                {"id":"msg_1","type":"message","role":"assistant","model":"claude-x",
                 "content":[{"type":"tool_use","id":"toolu_1","name":"aether_json_output","input":{"city":"Paris"}}],
                 "stop_reason":"tool_use","usage":{"input_tokens":10,"output_tokens":5}}
                """));

        var completion = (ProviderResponse.Completion) adapter().invoke(formatted(WEATHER, List.of(), null, false));

        var choice = completion.response().choices().getFirst();
        assertThat(JSON.readTree(choice.message().content())).isEqualTo(JSON.readTree("{\"city\":\"Paris\"}"));
        assertThat(choice.message().toolCalls()).isEmpty();
        assertThat(choice.finishReason()).isEqualTo("stop");
    }

    @Test
    void streamsTheOutputToolsInputAsTextDeltas() {
        server.enqueue(sse("""
                event: message_start
                data: {"type":"message_start","message":{"id":"msg_01","usage":{"input_tokens":3,"output_tokens":1}}}

                event: content_block_start
                data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"toolu_1","name":"aether_json_output","input":{}}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\\"city\\":"}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"\\"Paris\\"}"}}

                event: message_delta
                data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":7}}

                event: message_stop
                data: {"type":"message_stop"}

                """));

        var chunks = stream(adapter(), formatted(WEATHER, List.of(), null, true));

        assertThat(chunks.stream().map(ProviderResponse.StreamChunk::deltaContent).reduce("", String::concat)).isEqualTo("{\"city\":\"Paris\"}");
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.toolCallDeltas()).isEmpty());
        assertThat(chunks.getLast().finishReason()).isEqualTo("stop");
    }

    @ParameterizedTest
    @CsvSource({
            "max_tokens, length",
            "model_context_window_exceeded, length",
            "tool_use, stop",
            "end_turn, stop",
            "stop_sequence, stop"
    })
    void aJsonAnswerGivesTheReasonTheProviderGaveStreamedOrNot(String stopReason, String finishReason) {
        server.enqueue(json("""
                {"id":"msg_1","type":"message","role":"assistant","model":"claude-x",
                 "content":[{"type":"tool_use","id":"toolu_1","name":"aether_json_output","input":{}}],
                 "stop_reason":"%s","usage":{"input_tokens":10,"output_tokens":5}}
                """.formatted(stopReason)));
        server.enqueue(sse("""
                data: {"type":"message_start","message":{"id":"msg_01","usage":{"input_tokens":3,"output_tokens":1}}}

                data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"toolu_1","name":"aether_json_output","input":{}}}

                data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\\"city\\": \\"Par"}}

                data: {"type":"message_delta","delta":{"stop_reason":"%s"},"usage":{"output_tokens":7}}

                data: {"type":"message_stop"}

                """.formatted(stopReason)));

        var completion = (ProviderResponse.Completion) adapter().invoke(formatted(WEATHER, List.of(), null, false));
        var chunks = stream(adapter(), formatted(WEATHER, List.of(), null, true));

        assertThat(completion.response().choices().getFirst().finishReason()).isEqualTo(finishReason);
        assertThat(chunks.getLast().finishReason()).isEqualTo(finishReason);
        assertThat(chunks).extracting(ProviderResponse.StreamChunk::deltaContent).containsExactly("{\"city\": \"Par", "");
    }

    @Test
    void refusesAJsonFormatTogetherWithThinkingOrTheClientsOwnTools() {
        server.enqueue(json(TEXT_RESPONSE));
        server.enqueue(json(TEXT_RESPONSE));
        var withThinking = adapter().invoke(formatted(WEATHER, List.of(), new com.aether.gateway.core.domain.ThinkingConfig(2048), false));
        var withTools = adapter().invoke(formatted(WEATHER,
                List.of("{\"type\":\"function\",\"function\":{\"name\":\"f\",\"parameters\":{\"type\":\"object\"}}}"), null, false));

        assertThat(withThinking).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.httpStatus()).isEqualTo(400);
            assertThat(error.errorCode()).isEqualTo("response_format_not_supported");
        });
        assertThat(withTools).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                error -> assertThat(error.errorCode()).isEqualTo("response_format_not_supported"));
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void streamsThinkingAndSignatureDeltasAsReasoningChunks() {
        server.enqueue(sse("""
                event: message_start
                data: {"type":"message_start","message":{"id":"msg_01","usage":{"input_tokens":3,"output_tokens":1}}}

                event: content_block_start
                data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Hmm."}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"sig-1"}}

                event: content_block_start
                data: {"type":"content_block_start","index":1,"content_block":{"type":"redacted_thinking","data":"opaque"}}

                event: content_block_start
                data: {"type":"content_block_start","index":2,"content_block":{"type":"text","text":""}}

                event: content_block_delta
                data: {"type":"content_block_delta","index":2,"delta":{"type":"text_delta","text":"42"}}

                event: message_delta
                data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":30}}

                event: message_stop
                data: {"type":"message_stop"}

                """));

        var chunks = stream(adapter(), thinkingRequest(2048, new ChatMessage("user", "q")));

        assertThat(chunks).hasSize(5);
        assertThat(chunks.get(0).thinkingDelta()).isEqualTo(ThinkingBlock.thinking("Hmm.", null));
        assertThat(chunks.get(0).deltaContent()).isEmpty();
        assertThat(chunks.get(1).thinkingDelta()).isEqualTo(ThinkingBlock.thinking(null, "sig-1"));
        assertThat(chunks.get(2).thinkingDelta()).isEqualTo(ThinkingBlock.redacted("opaque"));
        assertThat(chunks.get(3).deltaContent()).isEqualTo("42");
        assertThat(chunks.get(3).thinkingDelta()).isNull();
        assertThat(chunks.get(4).usage()).isEqualTo(Usage.of(3, 30));
    }
}
