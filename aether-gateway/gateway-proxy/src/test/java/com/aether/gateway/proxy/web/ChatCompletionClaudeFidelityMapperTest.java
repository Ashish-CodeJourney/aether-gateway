package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.Usage;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ChatCompletionClaudeFidelityMapperTest {

    private static final JsonMapper SNAKE = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    private final ChatCompletionDtoMapper mapper = new ChatCompletionDtoMapper();

    private ChatCompletionRequest parse(String body) {
        return mapper.toDomain(SNAKE.readValue(body, ChatCompletionRequestDto.class));
    }

    @Test
    void flattensTextContentPartsAndKeepsTheirCacheControlMarker() {
        var request = parse("""
                {"model":"claude","messages":[{"role":"user","content":[
                  {"type":"text","text":"a long ","cache_control":{"type":"ephemeral"}},
                  {"type":"text","text":"document","cache_control":{"type":"ephemeral","ttl":"1h"}}]}]}
                """);

        assertThat(request.messages().getFirst())
                .isEqualTo(new ChatMessage("user", "a long document").withCacheControl(new CacheControl("ephemeral", "1h")));
    }

    @Test
    void acceptsAMessageLevelCacheControlMarker() {
        var request = parse("""
                {"model":"claude","messages":[{"role":"system","content":"be terse","cache_control":{"type":"ephemeral"}}]}
                """);

        assertThat(request.messages().getFirst().cacheControl()).isEqualTo(CacheControl.EPHEMERAL);
    }

    @Test
    void leavesAPlainStringMessageUnmarked() {
        var request = parse("""
                {"model":"claude","messages":[{"role":"user","content":"hi"}]}
                """);

        assertThat(request.messages().getFirst()).isEqualTo(new ChatMessage("user", "hi"));
    }

    @Test
    void mapsAnExplicitThinkingParam() {
        var request = parse("""
                {"model":"claude","messages":[{"role":"user","content":"hi"}],"thinking":{"type":"enabled","budget_tokens":3000}}
                """);

        assertThat(request.thinking()).isEqualTo(new ThinkingConfig(3000));
    }

    @Test
    void ignoresADisabledThinkingParam() {
        var request = parse("""
                {"model":"claude","messages":[{"role":"user","content":"hi"}],"thinking":{"type":"disabled"}}
                """);

        assertThat(request.thinking()).isNull();
    }

    @Test
    void mapsReasoningEffortToABudget() {
        var request = parse("""
                {"model":"claude","messages":[{"role":"user","content":"hi"}],"reasoning_effort":"medium"}
                """);

        assertThat(request.thinking()).isEqualTo(new ThinkingConfig(8192));
    }

    @Test
    void anExplicitThinkingBudgetWinsOverReasoningEffort() {
        var request = parse("""
                {"model":"claude","messages":[{"role":"user","content":"hi"}],"reasoning_effort":"high","thinking":{"type":"enabled","budget_tokens":2000}}
                """);

        assertThat(request.thinking()).isEqualTo(new ThinkingConfig(2000));
    }

    @Test
    void rejectsAThinkingBudgetBelowTheMinimum() {
        assertThatThrownBy(() -> parse("""
                {"model":"claude","messages":[{"role":"user","content":"hi"}],"thinking":{"type":"enabled","budget_tokens":10}}
                """)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsAnAssistantTurnsThinkingBlocksBackForReplay() {
        var request = parse("""
                {"model":"claude","messages":[
                  {"role":"user","content":"weather?"},
                  {"role":"assistant","content":null,
                   "thinking_blocks":[{"type":"thinking","thinking":"need it","signature":"sig-1"},{"type":"redacted_thinking","data":"opaque"}],
                   "tool_calls":[{"id":"t1","type":"function","function":{"name":"w","arguments":"{}"}}]}]}
                """);

        assertThat(request.messages().get(1).thinkingBlocks())
                .containsExactly(ThinkingBlock.thinking("need it", "sig-1"), ThinkingBlock.redacted("opaque"));
    }

    @Test
    void returnsReasoningContentAndThinkingBlocksOnTheResponseMessage() {
        var message = new ChatMessage("assistant", "42", List.of(), null, null,
                List.of(ThinkingBlock.thinking("Let me ", "s1"), ThinkingBlock.redacted("x"), ThinkingBlock.thinking("see.", "s2")));
        var response = new ChatCompletionResponse("id", "chat.completion", 1L, "claude",
                List.of(new ChatCompletionChoice(0, message, "stop")), Usage.of(1, 1));

        JsonNode body = SNAKE.readTree(mapper.toJson(mapper.toDto(response))).get("choices").get(0).get("message");

        assertThat(body.get("reasoning_content").asString()).isEqualTo("Let me see.");
        assertThat(body.get("thinking_blocks")).isEqualTo(SNAKE.readTree("""
                [{"type":"thinking","thinking":"Let me ","signature":"s1"},{"type":"redacted_thinking","data":"x"},
                 {"type":"thinking","thinking":"see.","signature":"s2"}]"""));
    }

    @Test
    void omitsReasoningFieldsWhenThereWasNoThinking() {
        var response = new ChatCompletionResponse("id", "chat.completion", 1L, "claude",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), Usage.of(1, 1));

        JsonNode body = SNAKE.readTree(mapper.toJson(mapper.toDto(response))).get("choices").get(0).get("message");

        assertThat(body.has("reasoning_content")).isFalse();
        assertThat(body.has("thinking_blocks")).isFalse();
        assertThat(body.has("cache_control")).isFalse();
    }

    @Test
    void streamsAThinkingDeltaAsReasoningContent() {
        var chunk = ProviderResponse.StreamChunk.thinking("s", 0, ThinkingBlock.thinking("Hmm.", null));

        JsonNode delta = SNAKE.readTree(mapper.toJson(mapper.toDto(chunk, "claude"))).get("choices").get(0).get("delta");

        assertThat(delta.get("reasoning_content").asString()).isEqualTo("Hmm.");
        assertThat(delta.has("content")).isFalse();
        assertThat(delta.has("thinking_blocks")).isFalse();
    }

    @Test
    void streamsASignatureOrRedactedBlockAsAThinkingBlockFragment() {
        var signature = ProviderResponse.StreamChunk.thinking("s", 0, ThinkingBlock.thinking(null, "sig-1"));

        JsonNode delta = SNAKE.readTree(mapper.toJson(mapper.toDto(signature, "claude"))).get("choices").get(0).get("delta");

        assertThat(delta.has("reasoning_content")).isFalse();
        assertThat(delta.get("thinking_blocks")).isEqualTo(SNAKE.readTree("[{\"type\":\"thinking\",\"signature\":\"sig-1\"}]"));
    }

    @Test
    void reportsProviderCacheTokensInUsageDetails() {
        var response = new ChatCompletionResponse("id", "chat.completion", 1L, "claude",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), Usage.withCache(10, 4, 200, 3000));

        JsonNode usage = SNAKE.readTree(mapper.toJson(mapper.toDto(response))).get("usage");

        assertThat(usage.get("prompt_tokens").asInt()).isEqualTo(3210);
        assertThat(usage.get("prompt_tokens_details").get("cached_tokens").asInt()).isEqualTo(3000);
        assertThat(usage.get("cache_creation_input_tokens").asInt()).isEqualTo(200);
        assertThat(usage.get("cache_read_input_tokens").asInt()).isEqualTo(3000);
    }
}
