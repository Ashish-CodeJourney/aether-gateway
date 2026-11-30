package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
}
