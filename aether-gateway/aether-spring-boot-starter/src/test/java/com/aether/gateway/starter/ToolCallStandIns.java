package com.aether.gateway.starter;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.aether.gateway.starter.WireStandIns.eventStream;
import static com.aether.gateway.starter.WireStandIns.frame;
import static com.aether.gateway.starter.WireStandIns.json;
import static com.aether.gateway.starter.WireStandIns.text;

/**
 * The provider APIs of {@link WireStandIns}, asked with tools: each says
 * a few words and calls two tools, in the way its real API does it.
 * Streamed, the text comes in pieces, and so do the arguments where the
 * API splits them. A request that holds {@value #TOOL_RESULT} already has
 * the results, and gets the plain answer.
 */
final class ToolCallStandIns extends Dispatcher {

    static final String TOOL_RESULT = "it-has-shipped";

    private final Dispatcher plainAnswers = new WireStandIns();

    @Override
    public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
        String path = request.getRequestUrl().encodedPath();
        String body = request.getBody().clone().readUtf8();
        if (body.contains(TOOL_RESULT) || path.endsWith("/token")) {
            return plainAnswers.dispatch(request);
        }
        boolean streamed = body.contains("\"stream\":true");
        if (path.endsWith("/chat/completions")) {
            return streamed ? serverSentEvents(OPENAI_CHUNKS, "[DONE]") : json(OPENAI);
        }
        if (path.endsWith("/api/chat")) {
            return streamed ? text("application/x-ndjson", String.join("\n", OLLAMA_LINES) + "\n") : json(OLLAMA);
        }
        if (path.endsWith(":streamGenerateContent")) {
            return serverSentEvents(GEMINI_CHUNKS);
        }
        if (path.endsWith(":generateContent")) {
            return json(GEMINI);
        }
        if (path.endsWith("/messages")) {
            return streamed ? serverSentEvents(CLAUDE_EVENTS) : json(CLAUDE);
        }
        if (path.endsWith(":streamRawPredict")) {
            return serverSentEvents(CLAUDE_EVENTS);
        }
        if (path.endsWith(":rawPredict") || path.endsWith("/invoke")) {
            return json(CLAUDE);
        }
        if (path.endsWith("/invoke-with-response-stream")) {
            return eventStream(Stream.of(CLAUDE_EVENTS).map(event -> frame("chunk", "{\"bytes\":\""
                    + Base64.getEncoder().encodeToString(event.getBytes(StandardCharsets.UTF_8)) + "\"}")));
        }
        if (path.endsWith("/converse")) {
            return json(CONVERSE);
        }
        if (path.endsWith("/converse-stream")) {
            return eventStream(CONVERSE_FRAMES.get());
        }
        return new MockResponse().setResponseCode(404).setBody("no stand-in for " + path);
    }

    private static MockResponse serverSentEvents(String[] events, String... more) {
        return text("text/event-stream", Stream.concat(Stream.of(events), Stream.of(more))
                .map(event -> "data: " + event + "\n\n").collect(Collectors.joining()));
    }

    private static final String OPENAI = """
            {"id":"c1","object":"chat.completion","created":1,"model":"m",
             "choices":[{"index":0,"message":{"role":"assistant","content":"Let me look.","tool_calls":[
               {"id":"call_a","type":"function","function":{"name":"lookup_order","arguments":"{\\"id\\":42}"}},
               {"id":"call_b","type":"function","function":{"name":"list_orders","arguments":"{\\"page\\":1}"}}]},
               "finish_reason":"tool_calls"}],
             "usage":{"prompt_tokens":1000,"completion_tokens":500,"total_tokens":1500}}""";

    private static final String[] OPENAI_CHUNKS = {
            openAiChunk("{\"role\":\"assistant\",\"content\":\"Let me \"}", "null"),
            openAiChunk("{\"content\":\"look.\"}", "null"),
            openAiChunk("{\"tool_calls\":[{\"index\":0,\"id\":\"call_a\",\"type\":\"function\",\"function\":{\"name\":\"lookup_order\",\"arguments\":\"\"}}]}", "null"),
            openAiChunk("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"{\\\"id\\\"\"}}]}", "null"),
            openAiChunk("{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\":42}\"}}]}", "null"),
            openAiChunk("{\"tool_calls\":[{\"index\":1,\"id\":\"call_b\",\"type\":\"function\",\"function\":{\"name\":\"list_orders\",\"arguments\":\"\"}}]}", "null"),
            openAiChunk("{\"tool_calls\":[{\"index\":1,\"function\":{\"arguments\":\"{\\\"page\\\":1}\"}}]}", "null"),
            openAiChunk("{}", "\"tool_calls\""),
            "{\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[],"
                    + "\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":500,\"total_tokens\":1500}}"};

    private static String openAiChunk(String delta, String finishReason) {
        return "{\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,\"delta\":"
                + delta + ",\"finish_reason\":" + finishReason + "}]}";
    }

    private static final String OLLAMA_CALL_A = "{\"function\":{\"name\":\"lookup_order\",\"arguments\":{\"id\":42}}}";
    private static final String OLLAMA_CALL_B = "{\"function\":{\"name\":\"list_orders\",\"arguments\":{\"page\":1}}}";

    private static final String OLLAMA = ollama("{\"role\":\"assistant\",\"content\":\"Let me look.\",\"tool_calls\":["
            + OLLAMA_CALL_A + "," + OLLAMA_CALL_B + "]}", true);

    private static final String[] OLLAMA_LINES = {
            ollama("{\"role\":\"assistant\",\"content\":\"Let me \"}", false),
            ollama("{\"role\":\"assistant\",\"content\":\"look.\"}", false),
            ollama("{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":[" + OLLAMA_CALL_A + "]}", false),
            ollama("{\"role\":\"assistant\",\"content\":\"\",\"tool_calls\":[" + OLLAMA_CALL_B + "]}", false),
            ollama("{\"role\":\"assistant\",\"content\":\"\"}", true)};

    private static String ollama(String message, boolean done) {
        return "{\"model\":\"m\",\"created_at\":\"2026-01-01T00:00:00Z\",\"message\":" + message + ",\"done\":" + done
                + (done ? ",\"done_reason\":\"stop\",\"prompt_eval_count\":1000,\"eval_count\":500}" : "}");
    }

    private static final String GEMINI_CALL_A = "{\"functionCall\":{\"name\":\"lookup_order\",\"args\":{\"id\":42}}}";
    private static final String GEMINI_CALL_B = "{\"functionCall\":{\"name\":\"list_orders\",\"args\":{\"page\":1}}}";

    private static final String GEMINI = gemini("{\"text\":\"Let me look.\"}," + GEMINI_CALL_A + "," + GEMINI_CALL_B, true);

    private static final String[] GEMINI_CHUNKS = {
            gemini("{\"text\":\"Let me \"}", false), gemini("{\"text\":\"look.\"}", false),
            gemini(GEMINI_CALL_A, false), gemini(GEMINI_CALL_B, true)};

    private static String gemini(String parts, boolean last) {
        return "{\"candidates\":[{\"content\":{\"parts\":[" + parts + "],\"role\":\"model\"}" + (last ? ",\"finishReason\":\"STOP\"" : "")
                + ",\"index\":0}],\"usageMetadata\":{\"promptTokenCount\":1000,\"candidatesTokenCount\":500,\"totalTokenCount\":1500}}";
    }

    private static final String CLAUDE = """
            {"id":"msg_1","type":"message","role":"assistant","model":"m","content":[
              {"type":"thinking","thinking":"Two lookups.","signature":"sig"},
              {"type":"text","text":"Let me look."},
              {"type":"tool_use","id":"call_a","name":"lookup_order","input":{"id":42}},
              {"type":"tool_use","id":"call_b","name":"list_orders","input":{"page":1}}],
             "stop_reason":"tool_use","usage":{"input_tokens":1000,"output_tokens":500}}""";

    private static final String[] CLAUDE_EVENTS = {
            "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"m\",\"content\":[],"
                    + "\"usage\":{\"input_tokens\":1000,\"output_tokens\":1}}}",
            "{\"type\":\"content_block_start\",\"index\":0,\"content_block\":{\"type\":\"thinking\",\"thinking\":\"\",\"signature\":\"\"}}",
            claudeDelta(0, "{\"type\":\"thinking_delta\",\"thinking\":\"Two \"}"),
            claudeDelta(0, "{\"type\":\"thinking_delta\",\"thinking\":\"lookups.\"}"),
            claudeDelta(0, "{\"type\":\"signature_delta\",\"signature\":\"sig\"}"),
            "{\"type\":\"content_block_start\",\"index\":1,\"content_block\":{\"type\":\"text\",\"text\":\"\"}}",
            claudeDelta(1, "{\"type\":\"text_delta\",\"text\":\"Let me \"}"),
            claudeDelta(1, "{\"type\":\"text_delta\",\"text\":\"look.\"}"),
            "{\"type\":\"content_block_start\",\"index\":2,\"content_block\":{\"type\":\"tool_use\",\"id\":\"call_a\",\"name\":\"lookup_order\",\"input\":{}}}",
            claudeDelta(2, "{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"id\\\"\"}"),
            claudeDelta(2, "{\"type\":\"input_json_delta\",\"partial_json\":\":42}\"}"),
            "{\"type\":\"content_block_start\",\"index\":3,\"content_block\":{\"type\":\"tool_use\",\"id\":\"call_b\",\"name\":\"list_orders\",\"input\":{}}}",
            claudeDelta(3, "{\"type\":\"input_json_delta\",\"partial_json\":\"{\\\"page\\\":1}\"}"),
            "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"tool_use\"},\"usage\":{\"output_tokens\":500}}",
            "{\"type\":\"message_stop\"}"};

    private static String claudeDelta(int block, String delta) {
        return "{\"type\":\"content_block_delta\",\"index\":" + block + ",\"delta\":" + delta + "}";
    }

    private static final String CONVERSE = """
            {"output":{"message":{"role":"assistant","content":[
               {"text":"Let me look."},
               {"toolUse":{"toolUseId":"call_a","name":"lookup_order","input":{"id":42}}},
               {"toolUse":{"toolUseId":"call_b","name":"list_orders","input":{"page":1}}}]}},
             "stopReason":"tool_use","usage":{"inputTokens":1000,"outputTokens":500,"totalTokens":1500}}""";

    private static final java.util.function.Supplier<Stream<byte[]>> CONVERSE_FRAMES = () -> Stream.of(
            frame("messageStart", "{\"role\":\"assistant\"}"),
            frame("contentBlockDelta", "{\"contentBlockIndex\":0,\"delta\":{\"text\":\"Let me \"}}"),
            frame("contentBlockDelta", "{\"contentBlockIndex\":0,\"delta\":{\"text\":\"look.\"}}"),
            frame("contentBlockStart", "{\"contentBlockIndex\":1,\"start\":{\"toolUse\":{\"toolUseId\":\"call_a\",\"name\":\"lookup_order\"}}}"),
            frame("contentBlockDelta", "{\"contentBlockIndex\":1,\"delta\":{\"toolUse\":{\"input\":\"{\\\"id\\\"\"}}}"),
            frame("contentBlockDelta", "{\"contentBlockIndex\":1,\"delta\":{\"toolUse\":{\"input\":\":42}\"}}}"),
            frame("contentBlockStart", "{\"contentBlockIndex\":2,\"start\":{\"toolUse\":{\"toolUseId\":\"call_b\",\"name\":\"list_orders\"}}}"),
            frame("contentBlockDelta", "{\"contentBlockIndex\":2,\"delta\":{\"toolUse\":{\"input\":\"{\\\"page\\\":1}\"}}}"),
            frame("messageStop", "{\"stopReason\":\"tool_use\"}"),
            frame("metadata", "{\"usage\":{\"inputTokens\":1000,\"outputTokens\":500,\"totalTokens\":1500}}"));
}
