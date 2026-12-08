package com.aether.gateway.proxy.web.anthropic;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class AnthropicStreamTranslationTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static String textChunk(String content, String finishReason) {
        String finish = finishReason == null ? "null" : "\"" + finishReason + "\"";
        return """
                {"id":"c","object":"chat.completion.chunk","created":1,"model":"m",
                 "choices":[{"index":0,"delta":{"content":"%s"},"finish_reason":%s}]}
                """.formatted(content, finish);
    }

    private static String toolChunk(String id, String name, String arguments) {
        String idAndName = id == null ? "" : "\"id\":\"%s\",\"type\":\"function\",".formatted(id);
        String nameField = name == null ? "" : "\"name\":\"%s\",".formatted(name);
        return """
                {"id":"c","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,%s"function":{%s"arguments":%s}}]},"finish_reason":null}]}
                """.formatted(idAndName, nameField, JSON.writeValueAsString(arguments));
    }

    private static List<AnthropicSseEvent> translate(String... openAiData) {
        AnthropicStreamTranslation.Step start = AnthropicStreamTranslation.start("msg_1", "claude-x");
        List<AnthropicStreamTranslation.Step> steps = Stream.of(openAiData)
                .reduce(List.of(start),
                        (acc, data) -> Stream.concat(acc.stream(), Stream.of(AnthropicStreamTranslation.next(acc.getLast().state(), data))).toList(),
                        (a, b) -> b);
        return steps.stream().flatMap(step -> step.events().stream()).toList();
    }

    private static List<String> names(List<AnthropicSseEvent> events) {
        return events.stream().map(AnthropicSseEvent::event).toList();
    }

    @Test
    void opensWithMessageStartAndPing() {
        List<AnthropicSseEvent> events = translate();

        assertThat(names(events)).containsExactly("message_start", "ping");
        assertThat(events.getFirst().data()).isEqualTo(JSON.readTree("""
                {"type":"message_start","message":{"id":"msg_1","type":"message","role":"assistant","model":"claude-x",
                 "content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":0,"output_tokens":0}}}
                """));
        assertThat(events.getLast().data()).isEqualTo(JSON.readTree("{\"type\":\"ping\"}"));
    }

    @Test
    void textDeltasShareOneTextBlockClosedAtTheEnd() {
        List<AnthropicSseEvent> events = translate(textChunk("Hel", null), textChunk("lo", null), textChunk("", "stop"), "[DONE]");

        assertThat(names(events)).containsExactly(
                "message_start", "ping",
                "content_block_start", "content_block_delta", "content_block_delta",
                "content_block_stop", "message_delta", "message_stop");
        assertThat(events.get(2).data()).isEqualTo(JSON.readTree("""
                {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}
                """));
        assertThat(events.get(3).data()).isEqualTo(JSON.readTree("""
                {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hel"}}
                """));
        assertThat(events.get(5).data()).isEqualTo(JSON.readTree("{\"type\":\"content_block_stop\",\"index\":0}"));
        assertThat(events.get(6).data()).isEqualTo(JSON.readTree("""
                {"type":"message_delta","delta":{"stop_reason":"end_turn","stop_sequence":null},"usage":{"input_tokens":0,"output_tokens":0}}
                """));
        assertThat(events.get(7).data()).isEqualTo(JSON.readTree("{\"type\":\"message_stop\"}"));
    }

    @Test
    void toolCallsOpenToolUseBlocksAfterClosingText() {
        List<AnthropicSseEvent> events = translate(
                textChunk("Checking", null),
                toolChunk("call_1", "get_weather", ""),
                toolChunk(null, null, "{\"city\":"),
                toolChunk(null, null, "\"Paris\"}"),
                textChunk("", "tool_calls"),
                "[DONE]");

        assertThat(names(events)).containsExactly(
                "message_start", "ping",
                "content_block_start", "content_block_delta", "content_block_stop",
                "content_block_start", "content_block_delta", "content_block_delta",
                "content_block_stop", "message_delta", "message_stop");
        assertThat(events.get(5).data()).isEqualTo(JSON.readTree("""
                {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call_1","name":"get_weather","input":{}}}
                """));
        assertThat(events.get(6).data()).isEqualTo(JSON.readTree("""
                {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\\"city\\":"}}
                """));
        assertThat(events.get(8).data().get("index").asInt()).isEqualTo(1);
        assertThat(events.get(9).data().get("delta").get("stop_reason").asString()).isEqualTo("tool_use");
    }

    @Test
    void aSecondToolCallOpensItsOwnBlock() {
        List<AnthropicSseEvent> events = translate(
                toolChunk("call_1", "a", "{}"),
                toolChunk("call_2", "b", "{}"),
                "[DONE]");

        List<JsonNode> starts = events.stream().filter(e -> e.event().equals("content_block_start")).map(AnthropicSseEvent::data).toList();
        assertThat(starts).extracting(start -> start.get("index").asInt()).containsExactly(0, 1);
        assertThat(starts).extracting(start -> start.get("content_block").get("name").asString()).containsExactly("a", "b");
    }

    private static String usageChunk(int promptTokens, int completionTokens) {
        return """
                {"id":"c","choices":[],"usage":{"prompt_tokens":%d,"completion_tokens":%d,"total_tokens":%d}}
                """.formatted(promptTokens, completionTokens, promptTokens + completionTokens);
    }

    private static JsonNode messageDeltaUsage(List<AnthropicSseEvent> events) {
        return events.stream()
                .filter(event -> event.event().equals("message_delta")).findFirst().orElseThrow().data().path("usage");
    }

    @Test
    void theFinalMessageDeltaReportsTheTokenUsageTheProviderSent() {
        List<AnthropicSseEvent> events = translate(textChunk("Hi", "stop"), usageChunk(42, 7), "[DONE]");

        var usage = messageDeltaUsage(events);
        assertThat(usage.path("input_tokens").asInt()).isEqualTo(42);
        assertThat(usage.path("output_tokens").asInt()).isEqualTo(7);
    }

    @Test
    void usageOnTheSameChunkAsTheLastTextIsReportedToo() {
        String textWithUsage = """
                {"id":"c","choices":[{"index":0,"delta":{"content":"Hi"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":5,"completion_tokens":2,"total_tokens":7}}
                """;

        var usage = messageDeltaUsage(translate(textWithUsage, "[DONE]"));

        assertThat(usage.path("input_tokens").asInt()).isEqualTo(5);
        assertThat(usage.path("output_tokens").asInt()).isEqualTo(2);
    }

    @Test
    void aStreamWithoutUsageStillReportsZeroTokens() {
        var usage = messageDeltaUsage(translate(textChunk("Hi", "stop"), "[DONE]"));

        assertThat(usage.path("output_tokens").asInt()).isZero();
    }

    @Test
    void anEmptyStreamStillEndsTheMessage() {
        assertThat(names(translate("[DONE]"))).containsExactly("message_start", "ping", "message_delta", "message_stop");
    }

    @Test
    void aMidStreamFailureBecomesAnAnthropicErrorEvent() {
        List<AnthropicSseEvent> events = translate(
                textChunk("Hi", null),
                "{\"error\":{\"message\":\"upstream broke\",\"type\":\"provider_error\",\"code\":502}}");

        assertThat(events.getLast().event()).isEqualTo("error");
        assertThat(events.getLast().data()).isEqualTo(JSON.readTree("""
                {"type":"error","error":{"type":"api_error","message":"upstream broke"}}
                """));
    }

    private static final String COST_SUMMARY = """
            {"id":"aether-1","object":"chat.completion.chunk","created":1,"model":"m","choices":[],
                 "usage":{"prompt_tokens":12,"completion_tokens":4,"total_tokens":16},
                 "aether":{"cost_usd":0.0012,"session_cost_usd":0.0040,"provider_cache_read_tokens":8,"provider_cache_write_tokens":2}}
            """;

    @Test
    void theMessageDeltaCarriesTheGatewaysCostSummaryUnderAVendorField() {
        List<AnthropicSseEvent> events = translate(textChunk("Hi", "stop"), COST_SUMMARY, "[DONE]");
        JsonNode messageDelta = events.stream().filter(event -> event.event().equals("message_delta")).findFirst().orElseThrow().data();

        assertThat(names(events)).containsExactly(
                "message_start", "ping", "content_block_start", "content_block_delta", "content_block_stop", "message_delta", "message_stop");
        assertThat(messageDelta.at("/usage/input_tokens").asInt()).isEqualTo(12);
        assertThat(messageDelta.at("/aether/cost_usd").decimalValue()).isEqualByComparingTo("0.0012");
        assertThat(messageDelta.at("/aether/session_cost_usd").decimalValue()).isEqualByComparingTo("0.0040");
        assertThat(messageDelta.at("/aether/provider_cache_read_tokens").asInt()).isEqualTo(8);
        assertThat(messageDelta.at("/aether/provider_cache_write_tokens").asInt()).isEqualTo(2);
    }

    @Test
    void aStreamWithoutACostSummaryHasNoVendorFieldOnTheMessageDelta() {
        List<AnthropicSseEvent> events = translate(textChunk("Hi", "stop"), "[DONE]");
        JsonNode messageDelta = events.stream().filter(event -> event.event().equals("message_delta")).findFirst().orElseThrow().data();

        assertThat(messageDelta.has("aether")).isFalse();
    }
}
