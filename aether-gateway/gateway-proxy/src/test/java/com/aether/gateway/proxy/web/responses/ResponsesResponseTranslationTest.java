package com.aether.gateway.proxy.web.responses;

import com.aether.gateway.proxy.web.ChatCompletionResponseDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.ChoiceDto;
import com.aether.gateway.proxy.web.ErrorEnvelopeDto;
import com.aether.gateway.proxy.web.FunctionCallDto;
import com.aether.gateway.proxy.web.ToolCallDto;
import com.aether.gateway.proxy.web.UsageDto;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ResponsesResponseTranslationTest {

    private static ChatCompletionResponseDto completion(ChatMessageDto message, String finishReason) {
        return new ChatCompletionResponseDto("chat-1", "chat.completion", 1_700_000_000L, "gpt-x",
                List.of(new ChoiceDto(0, message, finishReason)),
                new UsageDto(100, 20, 120, new UsageDto.PromptTokensDetailsDto(40), null, null));
    }

    @Test
    void aTextReplyIsOneCompletedMessageItemWithOutputText() {
        JsonNode response = ResponsesResponseTranslation.toResponse(completion(new ChatMessageDto("assistant", "Hello"), "stop"));

        assertThat(response.path("object").asString()).isEqualTo("response");
        assertThat(response.path("id").asString()).startsWith("resp_");
        assertThat(response.path("status").asString()).isEqualTo("completed");
        assertThat(response.path("model").asString()).isEqualTo("gpt-x");
        assertThat(response.path("created_at").asLong()).isEqualTo(1_700_000_000L);
        JsonNode item = response.path("output").get(0);
        assertThat(item.path("type").asString()).isEqualTo("message");
        assertThat(item.path("role").asString()).isEqualTo("assistant");
        assertThat(item.path("status").asString()).isEqualTo("completed");
        assertThat(item.at("/content/0/type").asString()).isEqualTo("output_text");
        assertThat(item.at("/content/0/text").asString()).isEqualTo("Hello");
        assertThat(response.path("output_text").asString()).isEqualTo("Hello");
    }

    @Test
    void reportsUsageInResponsesShapeIncludingCachedTokens() {
        JsonNode usage = ResponsesResponseTranslation.toResponse(completion(new ChatMessageDto("assistant", "Hi"), "stop")).path("usage");

        assertThat(usage.path("input_tokens").asInt()).isEqualTo(100);
        assertThat(usage.path("output_tokens").asInt()).isEqualTo(20);
        assertThat(usage.path("total_tokens").asInt()).isEqualTo(120);
        assertThat(usage.at("/input_tokens_details/cached_tokens").asInt()).isEqualTo(40);
    }

    @Test
    void toolCallsBecomeFunctionCallItems() {
        var call = new ToolCallDto(null, "call_1", "function", new FunctionCallDto("get_weather", "{\"city\":\"Paris\"}"));
        JsonNode output = ResponsesResponseTranslation.toResponse(
                completion(new ChatMessageDto("assistant", null, List.of(call), null), "tool_calls")).path("output");

        assertThat(output).hasSize(1);
        assertThat(output.get(0).path("type").asString()).isEqualTo("function_call");
        assertThat(output.get(0).path("call_id").asString()).isEqualTo("call_1");
        assertThat(output.get(0).path("name").asString()).isEqualTo("get_weather");
        assertThat(output.get(0).path("arguments").asString()).isEqualTo("{\"city\":\"Paris\"}");
    }

    @Test
    void aReplyCutOffByTheTokenLimitIsIncomplete() {
        JsonNode response = ResponsesResponseTranslation.toResponse(completion(new ChatMessageDto("assistant", "Hel"), "length"));

        assertThat(response.path("status").asString()).isEqualTo("incomplete");
        assertThat(response.at("/incomplete_details/reason").asString()).isEqualTo("max_output_tokens");
    }

    @Test
    void errorsUseOpenAisErrorShape() {
        JsonNode error = ResponsesResponseTranslation.toError(
                new ErrorEnvelopeDto("https://aether.dev/problems/quota_exceeded", "quota_exceeded", 429, "Monthly budget used up", "/v1/responses"));

        assertThat(error.at("/error/message").asString()).isEqualTo("Monthly budget used up");
        assertThat(error.at("/error/code").asString()).isEqualTo("quota_exceeded");
        assertThat(error.at("/error/type").asString()).isEqualTo("rate_limit_error");
    }
}
