package com.aether.gateway.proxy.web.anthropic;

import com.aether.gateway.proxy.web.ChatCompletionResponseDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.ChoiceDto;
import com.aether.gateway.proxy.web.ErrorEnvelopeDto;
import com.aether.gateway.proxy.web.FunctionCallDto;
import com.aether.gateway.proxy.web.ToolCallDto;
import com.aether.gateway.proxy.web.UsageDto;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AnthropicResponseTranslationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static ChatCompletionResponseDto completion(ChatMessageDto message, String finishReason) {
        return new ChatCompletionResponseDto("chatcmpl-1", "chat.completion", 1L, "claude-x",
                List.of(new ChoiceDto(0, message, finishReason)), new UsageDto(11, 7, 18));
    }

    private static JsonNode messageJson(ChatCompletionResponseDto completion) {
        return JSON.valueToTree(AnthropicResponseTranslation.toMessage(completion));
    }

    @Test
    void aTextCompletionBecomesAnAnthropicMessage() {
        JsonNode message = messageJson(completion(new ChatMessageDto("assistant", "hi there"), "stop"));

        assertThat(message).isEqualTo(JSON.readTree("""
                {"id":"msg_chatcmpl-1","type":"message","role":"assistant","model":"claude-x",
                 "content":[{"type":"text","text":"hi there"}],
                 "stop_reason":"end_turn","stop_sequence":null,
                 "usage":{"input_tokens":11,"output_tokens":7}}
                """));
    }

    @Test
    void toolCallsBecomeToolUseBlocksWithParsedInput() {
        var call = new ToolCallDto(null, "call_1", "function", new FunctionCallDto("get_weather", "{\"city\":\"Paris\"}"));
        JsonNode message = messageJson(completion(new ChatMessageDto("assistant", null, List.of(call), null), "tool_calls"));

        assertThat(message.get("content")).isEqualTo(JSON.readTree("""
                [{"type":"tool_use","id":"call_1","name":"get_weather","input":{"city":"Paris"}}]
                """));
        assertThat(message.get("stop_reason").asString()).isEqualTo("tool_use");
    }

    @Test
    void textPrecedesToolUseAndEmptyTextIsDropped() {
        var call = new ToolCallDto(null, "call_1", "function", new FunctionCallDto("f", ""));
        JsonNode withText = messageJson(completion(new ChatMessageDto("assistant", "let me check", List.of(call), null), "tool_calls"));
        JsonNode emptyText = messageJson(completion(new ChatMessageDto("assistant", "", List.of(call), null), "tool_calls"));

        assertThat(withText.get("content").get(0).get("type").asString()).isEqualTo("text");
        assertThat(withText.get("content").get(1).get("input")).isEqualTo(JSON.readTree("{}"));
        assertThat(emptyText.get("content")).hasSize(1);
    }

    @Test
    void finishReasonsMapToStopReasons() {
        assertThat(AnthropicResponseTranslation.stopReason("stop")).isEqualTo("end_turn");
        assertThat(AnthropicResponseTranslation.stopReason("length")).isEqualTo("max_tokens");
        assertThat(AnthropicResponseTranslation.stopReason("tool_calls")).isEqualTo("tool_use");
        assertThat(AnthropicResponseTranslation.stopReason(null)).isEqualTo("end_turn");
    }

    @Test
    void errorsTakeTheAnthropicErrorShapeAndTypeFromTheStatus() {
        JsonNode error = JSON.valueToTree(AnthropicResponseTranslation.toError(
                new ErrorEnvelopeDto("t", "unauthenticated", 401, "A valid API key is required.", "/v1/chat/completions")));

        assertThat(error).isEqualTo(JSON.readTree("""
                {"type":"error","error":{"type":"authentication_error","message":"A valid API key is required."}}
                """));
    }

    @Test
    void statusesMapToAnthropicErrorTypes() {
        assertThat(AnthropicResponseTranslation.errorType(400)).isEqualTo("invalid_request_error");
        assertThat(AnthropicResponseTranslation.errorType(401)).isEqualTo("authentication_error");
        assertThat(AnthropicResponseTranslation.errorType(403)).isEqualTo("permission_error");
        assertThat(AnthropicResponseTranslation.errorType(404)).isEqualTo("not_found_error");
        assertThat(AnthropicResponseTranslation.errorType(413)).isEqualTo("request_too_large");
        assertThat(AnthropicResponseTranslation.errorType(422)).isEqualTo("invalid_request_error");
        assertThat(AnthropicResponseTranslation.errorType(429)).isEqualTo("rate_limit_error");
        assertThat(AnthropicResponseTranslation.errorType(529)).isEqualTo("overloaded_error");
        assertThat(AnthropicResponseTranslation.errorType(503)).isEqualTo("overloaded_error");
        assertThat(AnthropicResponseTranslation.errorType(500)).isEqualTo("api_error");
        assertThat(AnthropicResponseTranslation.errorType(502)).isEqualTo("api_error");
    }
}
