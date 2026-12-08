package com.aether.gateway.proxy.web.responses;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class ResponsesStreamTranslationTest {

    private static String text(String content, String finish) {
        return """
                {"id":"c","object":"chat.completion.chunk","created":1,"model":"gpt-x",
                 "choices":[{"index":0,"delta":{"content":%s},"finish_reason":%s}]}
                """.formatted(content == null ? "null" : "\"" + content + "\"", finish == null ? "null" : "\"" + finish + "\"");
    }

    private static String toolStart(String id, String name) {
        return """
                {"id":"c","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"%s","type":"function","function":{"name":"%s","arguments":""}}]},"finish_reason":null}]}
                """.formatted(id, name);
    }

    private static String toolArgs(String fragment) {
        return """
                {"id":"c","choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":%s}}]},"finish_reason":null}]}
                """.formatted(new tools.jackson.databind.ObjectMapper().writeValueAsString(fragment));
    }

    private static final String USAGE = """
            {"id":"c","choices":[],"usage":{"prompt_tokens":12,"completion_tokens":4,"total_tokens":16}}
            """;

    private static List<JsonNode> translate(String... chunks) {
        ResponsesStreamTranslation.Step start = ResponsesStreamTranslation.start("resp_1", "gpt-x", 1_700_000_000L);
        List<ResponsesStreamTranslation.Step> steps = Stream.of(chunks)
                .reduce(List.of(start),
                        (acc, data) -> Stream.concat(acc.stream(), Stream.of(ResponsesStreamTranslation.next(acc.getLast().state(), data))).toList(),
                        (a, b) -> b);
        return steps.stream().flatMap(step -> step.events().stream()).toList();
    }

    private static List<String> types(List<JsonNode> events) {
        return events.stream().map(event -> event.path("type").asString()).toList();
    }

    @Test
    void aTextStreamProducesTheResponsesEventSequence() {
        var events = translate(text("Hel", null), text("lo", null), text("", "stop"), USAGE, "[DONE]");

        assertThat(types(events)).containsExactly(
                "response.created", "response.in_progress",
                "response.output_item.added", "response.content_part.added",
                "response.output_text.delta", "response.output_text.delta",
                "response.output_text.done", "response.content_part.done", "response.output_item.done",
                "response.completed");
        assertThat(events.get(4).path("delta").asString()).isEqualTo("Hel");
        assertThat(events.get(6).path("text").asString()).isEqualTo("Hello");
    }

    @Test
    void sequenceNumbersCountUpFromZero() {
        var events = translate(text("Hi", "stop"), "[DONE]");

        assertThat(events.stream().map(event -> event.path("sequence_number").asInt()).toList())
                .isEqualTo(IntStream.range(0, events.size()).boxed().toList());
    }

    @Test
    void theCompletedEventCarriesTheWholeResponseWithUsage() {
        var completed = translate(text("Hello", "stop"), USAGE, "[DONE]").getLast().path("response");

        assertThat(completed.path("status").asString()).isEqualTo("completed");
        assertThat(completed.path("id").asString()).isEqualTo("resp_1");
        assertThat(completed.at("/output/0/content/0/text").asString()).isEqualTo("Hello");
        assertThat(completed.at("/usage/input_tokens").asInt()).isEqualTo(12);
        assertThat(completed.at("/usage/output_tokens").asInt()).isEqualTo(4);
    }

    @Test
    void aFunctionCallStreamsItsArgumentsAndEndsAsACompletedItem() {
        var events = translate(toolStart("call_1", "get_weather"), toolArgs("{\"city\":"), toolArgs("\"Paris\"}"), text(null, "tool_calls"), "[DONE]");

        assertThat(types(events)).containsExactly(
                "response.created", "response.in_progress",
                "response.output_item.added",
                "response.function_call_arguments.delta", "response.function_call_arguments.delta",
                "response.function_call_arguments.done", "response.output_item.done",
                "response.completed");
        assertThat(events.get(2).at("/item/type").asString()).isEqualTo("function_call");
        assertThat(events.get(2).at("/item/call_id").asString()).isEqualTo("call_1");
        assertThat(events.get(5).path("arguments").asString()).isEqualTo("{\"city\":\"Paris\"}");
        assertThat(events.getLast().at("/response/output/0/name").asString()).isEqualTo("get_weather");
    }

    @Test
    void aReplyCutOffByTheTokenLimitEndsAsIncomplete() {
        var last = translate(text("Hel", "length"), "[DONE]").getLast();

        assertThat(last.path("type").asString()).isEqualTo("response.incomplete");
        assertThat(last.at("/response/incomplete_details/reason").asString()).isEqualTo("max_output_tokens");
    }

    @Test
    void aMidStreamFailureBecomesAnErrorEvent() {
        var events = translate(text("Hi", null), "{\"error\":{\"code\":503,\"message\":\"upstream down\"}}");

        assertThat(events.getLast().path("type").asString()).isEqualTo("error");
        assertThat(events.getLast().path("message").asString()).isEqualTo("upstream down");
    }

    private static final String COST_SUMMARY = """
            {"id":"aether-1","object":"chat.completion.chunk","created":1,"model":"m","choices":[],
                 "usage":{"prompt_tokens":12,"completion_tokens":4,"total_tokens":16},
                 "aether":{"cost_usd":0.0012,"session_cost_usd":0.0040,"provider_cache_read_tokens":8,"provider_cache_write_tokens":2}}
            """;

    @Test
    void theCompletedResponseCarriesTheGatewaysCostSummaryUnderAVendorField() {
        var events = translate(text("Hello", "stop"), COST_SUMMARY, "[DONE]");
        var completed = events.getLast().path("response");

        assertThat(types(events)).doesNotContain("aether");
        assertThat(completed.at("/usage/input_tokens").asInt()).isEqualTo(12);
        assertThat(completed.at("/aether/cost_usd").decimalValue()).isEqualByComparingTo("0.0012");
        assertThat(completed.at("/aether/session_cost_usd").decimalValue()).isEqualByComparingTo("0.0040");
        assertThat(completed.at("/aether/provider_cache_read_tokens").asInt()).isEqualTo(8);
        assertThat(completed.at("/aether/provider_cache_write_tokens").asInt()).isEqualTo(2);
    }

    @Test
    void aStreamWithoutACostSummaryHasNoVendorField() {
        var completed = translate(text("Hello", "stop"), USAGE, "[DONE]").getLast().path("response");

        assertThat(completed.has("aether")).isFalse();
    }
}
