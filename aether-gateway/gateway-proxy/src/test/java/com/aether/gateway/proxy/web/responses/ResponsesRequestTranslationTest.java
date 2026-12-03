package com.aether.gateway.proxy.web.responses;

import com.aether.gateway.proxy.web.ChatCompletionRequestDto;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ResponsesRequestTranslationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static ChatCompletionRequestDto translate(String body) {
        return ResponsesRequestTranslation.toChatRequest(JSON.readTree(body));
    }

    @Test
    void aStringInputIsOneUserMessageAndInstructionsBecomeTheSystemMessage() {
        var chat = translate("{\"model\":\"gpt\",\"instructions\":\"Be brief.\",\"input\":\"Hi\"}");

        assertThat(chat.model()).isEqualTo("gpt");
        assertThat(chat.messages()).extracting(m -> m.role() + ":" + m.content()).containsExactly("system:Be brief.", "user:Hi");
    }

    @Test
    void inputItemsMapToMessagesIncludingFunctionCallsAndTheirOutputs() {
        var chat = translate("""
                {"model":"gpt","input":[
                  {"role":"developer","content":"Use tools."},
                  {"role":"user","content":[{"type":"input_text","text":"Weather in "},{"type":"input_text","text":"Paris?"}]},
                  {"type":"function_call","call_id":"call_1","name":"get_weather","arguments":"{\\"city\\":\\"Paris\\"}"},
                  {"type":"function_call_output","call_id":"call_1","output":"18C"},
                  {"role":"assistant","content":[{"type":"output_text","text":"It is 18C."}]}
                ]}
                """);

        assertThat(chat.messages()).extracting(m -> m.role()).containsExactly("system", "user", "assistant", "tool", "assistant");
        assertThat(chat.messages().get(1).content()).isEqualTo("Weather in Paris?");
        assertThat(chat.messages().get(2).toolCalls().getFirst().id()).isEqualTo("call_1");
        assertThat(chat.messages().get(2).toolCalls().getFirst().function().name()).isEqualTo("get_weather");
        assertThat(chat.messages().get(3).toolCallId()).isEqualTo("call_1");
        assertThat(chat.messages().get(3).content()).isEqualTo("18C");
        assertThat(chat.messages().get(4).content()).isEqualTo("It is 18C.");
    }

    @Test
    void consecutiveFunctionCallsJoinOneAssistantTurn() {
        var chat = translate("""
                {"model":"gpt","input":[
                  {"role":"user","content":"Both?"},
                  {"type":"function_call","call_id":"a","name":"f","arguments":"{}"},
                  {"type":"function_call","call_id":"b","name":"g","arguments":"{}"}
                ]}
                """);

        assertThat(chat.messages()).hasSize(2);
        assertThat(chat.messages().get(1).toolCalls()).extracting(call -> call.id()).containsExactly("a", "b");
    }

    @Test
    void functionToolsAndToolChoiceBecomeChatToolsAndChoice() {
        var chat = translate("""
                {"model":"gpt","input":"x",
                 "tools":[{"type":"function","name":"get_weather","description":"Weather","parameters":{"type":"object"},"strict":true}],
                 "tool_choice":{"type":"function","name":"get_weather"}}
                """);

        assertThat(chat.tools()).containsExactly(JSON.readTree("""
                {"type":"function","function":{"name":"get_weather","description":"Weather","parameters":{"type":"object"},"strict":true}}
                """));
        assertThat(chat.toolChoice()).isEqualTo(JSON.readTree("{\"type\":\"function\",\"function\":{\"name\":\"get_weather\"}}"));
    }

    @Test
    void samplingOutputLengthStreamingAndReasoningCarryOver() {
        var chat = translate("""
                {"model":"gpt","input":"x","stream":true,"temperature":0.2,"top_p":0.9,"max_output_tokens":300,
                 "reasoning":{"effort":"high"}}
                """);

        assertThat(chat.stream()).isTrue();
        assertThat(chat.temperature()).isEqualTo(0.2);
        assertThat(chat.topP()).isEqualTo(0.9);
        assertThat(chat.maxTokens()).isEqualTo(300);
        assertThat(chat.reasoningEffort()).isEqualTo("high");
    }

    @Test
    void refusesStatefulRequestsAndHostedTools() {
        assertThatThrownBy(() -> translate("{\"model\":\"gpt\",\"input\":\"x\",\"previous_response_id\":\"resp_1\"}"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("previous_response_id");
        assertThatThrownBy(() -> translate("{\"model\":\"gpt\",\"input\":\"x\",\"store\":true}"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("store");
        assertThatThrownBy(() -> translate("{\"model\":\"gpt\",\"input\":\"x\",\"tools\":[{\"type\":\"web_search\"}]}"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("web_search");
    }

    @Test
    void aJsonSchemaTextFormatBecomesAChatResponseFormat() {
        var chat = translate("""
                {"model":"gpt","input":"x","text":{"format":{"type":"json_schema","name":"weather","strict":true,
                 "schema":{"type":"object","properties":{"city":{"type":"string"}}}}}}
                """);

        assertThat(chat.responseFormat()).isEqualTo(JSON.readTree("""
                {"type":"json_schema","json_schema":{"name":"weather","strict":true,
                 "schema":{"type":"object","properties":{"city":{"type":"string"}}}}}
                """));
    }

    @Test
    void aJsonObjectTextFormatPassesThroughAndPlainTextAsksForNothing() {
        assertThat(translate("{\"model\":\"gpt\",\"input\":\"x\",\"text\":{\"format\":{\"type\":\"json_object\"}}}").responseFormat())
                .isEqualTo(JSON.readTree("{\"type\":\"json_object\"}"));
        assertThat(translate("{\"model\":\"gpt\",\"input\":\"x\",\"text\":{\"format\":{\"type\":\"text\"}}}").responseFormat()).isNull();
    }
}
