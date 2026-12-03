package com.aether.gateway.proxy.web.anthropic;

import com.aether.gateway.proxy.web.CacheControlDto;
import com.aether.gateway.proxy.web.ChatCompletionRequestDto;
import com.aether.gateway.proxy.web.ChatMessageDto;
import com.aether.gateway.proxy.web.FunctionCallDto;
import com.aether.gateway.proxy.web.ToolCallDto;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AnthropicRequestTranslationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static ChatCompletionRequestDto translate(String anthropicJson) {
        return AnthropicRequestTranslation.toChatRequest(JSON.readTree(anthropicJson));
    }

    @Test
    void carriesModelStreamTemperatureAndAPlainUserMessage() {
        var request = translate("""
                {"model":"claude-x","max_tokens":64,"stream":true,"temperature":0.2,
                 "messages":[{"role":"user","content":"hello"}]}
                """);

        assertThat(request.model()).isEqualTo("claude-x");
        assertThat(request.stream()).isTrue();
        assertThat(request.temperature()).isEqualTo(0.2);
        assertThat(request.messages()).containsExactly(new ChatMessageDto("user", "hello"));
    }

    @Test
    void absentStreamAndTemperatureStayUnset() {
        var request = translate("""
                {"model":"m","messages":[{"role":"user","content":"hi"}]}
                """);

        assertThat(request.stream()).isFalse();
        assertThat(request.temperature()).isNull();
        assertThat(request.tools()).isEmpty();
        assertThat(request.toolChoice()).isNull();
    }

    @Test
    void aStringSystemPromptBecomesALeadingSystemMessage() {
        var request = translate("""
                {"model":"m","system":"be terse","messages":[{"role":"user","content":"hi"}]}
                """);

        assertThat(request.messages()).containsExactly(
                new ChatMessageDto("system", "be terse"), new ChatMessageDto("user", "hi"));
    }

    @Test
    void aBlockSystemPromptJoinsItsTextBlocks() {
        var request = translate("""
                {"model":"m","system":[{"type":"text","text":"one"},{"type":"text","text":"two"}],
                 "messages":[{"role":"user","content":"hi"}]}
                """);

        assertThat(request.messages().getFirst()).isEqualTo(new ChatMessageDto("system", "one\ntwo"));
    }

    @Test
    void textBlocksInAMessageAreJoined() {
        var request = translate("""
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"text","text":"a"},{"type":"text","text":"b"}]}]}
                """);

        assertThat(request.messages()).containsExactly(new ChatMessageDto("user", "a\nb"));
    }

    @Test
    void assistantToolUseBlocksBecomeToolCalls() {
        var request = translate("""
                {"model":"m","messages":[{"role":"assistant","content":[
                  {"type":"text","text":"checking"},
                  {"type":"tool_use","id":"toolu_1","name":"get_weather","input":{"city":"Paris"}}]}]}
                """);

        assertThat(request.messages()).containsExactly(new ChatMessageDto("assistant", "checking",
                List.of(new ToolCallDto(null, "toolu_1", "function", new FunctionCallDto("get_weather", "{\"city\":\"Paris\"}"))),
                null));
    }

    @Test
    void aToolOnlyAssistantTurnHasNullContent() {
        var request = translate("""
                {"model":"m","messages":[{"role":"assistant","content":[
                  {"type":"tool_use","id":"toolu_1","name":"f","input":{}}]}]}
                """);

        assertThat(request.messages().getFirst().content()).isNull();
    }

    @Test
    void toolResultBlocksBecomeToolMessagesAheadOfAnyUserText() {
        var request = translate("""
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"tool_result","tool_use_id":"toolu_1","content":"18C"},
                  {"type":"tool_result","tool_use_id":"toolu_2","content":[{"type":"text","text":"rain"}]},
                  {"type":"text","text":"and now?"}]}]}
                """);

        assertThat(request.messages()).containsExactly(
                new ChatMessageDto("tool", "18C", null, "toolu_1"),
                new ChatMessageDto("tool", "rain", null, "toolu_2"),
                new ChatMessageDto("user", "and now?"));
    }

    @Test
    void toolDefinitionsBecomeFunctionTools() {
        var request = translate("""
                {"model":"m","messages":[{"role":"user","content":"hi"}],
                 "tools":[{"name":"get_weather","description":"Weather","input_schema":{"type":"object"}}]}
                """);

        assertThat(request.tools()).containsExactly(JSON.readTree("""
                {"type":"function","function":{"name":"get_weather","description":"Weather","parameters":{"type":"object"}}}
                """));
    }

    @Test
    void toolChoiceMapsToItsOpenAiEquivalent() {
        assertThat(toolChoiceFor("{\"type\":\"auto\"}")).isEqualTo("\"auto\"");
        assertThat(toolChoiceFor("{\"type\":\"any\"}")).isEqualTo("\"required\"");
        assertThat(toolChoiceFor("{\"type\":\"none\"}")).isEqualTo("\"none\"");
        assertThat(toolChoiceFor("{\"type\":\"tool\",\"name\":\"f\"}"))
                .isEqualTo("{\"type\":\"function\",\"function\":{\"name\":\"f\"}}");
    }

    private static String toolChoiceFor(String anthropicChoice) {
        return translate("""
                {"model":"m","messages":[{"role":"user","content":"hi"}],"tool_choice":%s}
                """.formatted(anthropicChoice)).toolChoice().toString();
    }

    @Test
    void aUserTurnOfOnlyToolResultsAddsNoEmptyUserMessage() {
        var request = translate("""
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"tool_result","tool_use_id":"toolu_1","content":"18C"}]}]}
                """);

        assertThat(request.messages()).containsExactly(new ChatMessageDto("tool", "18C", null, "toolu_1"));
    }

    @Test
    void carriesTheThinkingSettingThroughUnchanged() {
        var request = translate("""
                {"model":"m","thinking":{"type":"enabled","budget_tokens":4000},
                 "messages":[{"role":"user","content":"hi"}]}
                """);

        assertThat(request.thinking().path("type").asString()).isEqualTo("enabled");
        assertThat(request.thinking().path("budget_tokens").asInt()).isEqualTo(4000);
    }

    @Test
    void noThinkingSettingLeavesThinkingUnset() {
        var request = translate("""
                {"model":"m","messages":[{"role":"user","content":"hi"}]}
                """);

        assertThat(request.thinking()).isNull();
    }

    @Test
    void aCacheControlOnTheLastSystemBlockMarksTheSystemMessage() {
        var request = translate("""
                {"model":"m","system":[{"type":"text","text":"one"},{"type":"text","text":"two","cache_control":{"type":"ephemeral","ttl":"1h"}}],
                 "messages":[{"role":"user","content":"hi"}]}
                """);

        assertThat(request.messages().getFirst().cacheControl()).isEqualTo(new CacheControlDto("ephemeral", "1h"));
    }

    @Test
    void aCacheControlOnAUserTextBlockMarksTheUserMessage() {
        var request = translate("""
                {"model":"m","messages":[{"role":"user","content":[{"type":"text","text":"doc","cache_control":{"type":"ephemeral"}}]}]}
                """);

        assertThat(request.messages().getFirst().cacheControl()).isEqualTo(new CacheControlDto("ephemeral", null));
    }

    @Test
    void aCacheControlOnAToolResultMarksTheToolMessage() {
        var request = translate("""
                {"model":"m","messages":[{"role":"user","content":[
                  {"type":"tool_result","tool_use_id":"t1","content":"42","cache_control":{"type":"ephemeral"}}]}]}
                """);

        assertThat(request.messages().getFirst().cacheControl()).isEqualTo(new CacheControlDto("ephemeral", null));
    }

    @Test
    void unmarkedBlocksCarryNoCacheControl() {
        var request = translate("""
                {"model":"m","system":[{"type":"text","text":"s"}],"messages":[{"role":"user","content":[{"type":"text","text":"doc"}]}]}
                """);

        assertThat(request.messages()).allSatisfy(message -> assertThat(message.cacheControl()).isNull());
    }

    @Test
    void aCacheControlOnAToolDefinitionIsKeptOnTheFunctionTool() {
        var request = translate("""
                {"model":"m","messages":[{"role":"user","content":"hi"}],
                 "tools":[{"name":"lookup","input_schema":{"type":"object"},"cache_control":{"type":"ephemeral"}}]}
                """);

        assertThat(request.tools().getFirst().path("cache_control").path("type").asString()).isEqualTo("ephemeral");
    }

    @org.junit.jupiter.api.Test
    void mapsMaxTokensStopSequencesTopPAndTopK() {
        var dto = AnthropicRequestTranslation.toChatRequest(JSON.readTree("""
                {"model":"m","max_tokens":300,"stop_sequences":["END"],"top_p":0.8,"top_k":20,
                 "messages":[{"role":"user","content":"hi"}]}
                """));

        assertThat(dto.maxTokens()).isEqualTo(300);
        assertThat(dto.stop()).isEqualTo(JSON.readTree("[\"END\"]"));
        assertThat(dto.topP()).isEqualTo(0.8);
        assertThat(dto.topK()).isEqualTo(20);
    }
}
