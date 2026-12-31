package com.aether.gateway.starter;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.aether.gateway.starter.WireStandIns.eventStream;
import static com.aether.gateway.starter.WireStandIns.exceptionFrame;
import static com.aether.gateway.starter.WireStandIns.frame;
import static com.aether.gateway.starter.WireStandIns.json;
import static com.aether.gateway.starter.WireStandIns.text;

/**
 * The provider APIs of {@link WireStandIns}, each ending its answer in
 * one other way than well, as its real API does it. The answer has
 * the text {@value #TEXT} before it ends that way; the endings that only
 * a stream can have are for streamed calls. Claude, asked for JSON by a
 * forced tool, answers with {@value #JSON} as the input of that tool.
 */
final class EndingStandIns extends Dispatcher {

    static final String TEXT = "On its ";
    static final String JSON = "{\"status\":\"" + TEXT + "\"}";

    enum Ending {
        /** The answer reached the most tokens it may have. */
        TOKEN_LIMIT,
        /** The provider's content filter blocked the answer. Ollama has none. */
        CONTENT_FILTER,
        /** An error in the stream after the text, under the 200 that has already gone out. */
        ERROR_IN_THE_STREAM,
        /** The stream ends after the text and never says that it is complete. */
        CUT_SHORT,
        TOO_MANY_REQUESTS,
        KEY_REFUSED
    }

    private final Dispatcher tokens = new WireStandIns();
    private final Ending ending;

    EndingStandIns(Ending ending) {
        this.ending = ending;
    }

    @Override
    public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
        String path = request.getRequestUrl().encodedPath();
        String body = request.getBody().clone().readUtf8();
        boolean streamed = body.contains("\"stream\":true");
        boolean forcedJson = body.contains("aether_json_output");
        if (path.endsWith("/token")) {
            return tokens.dispatch(request);
        }
        if (ending == Ending.TOO_MANY_REQUESTS) {
            return json("{\"error\":{\"message\":\"slow down\"}}").setResponseCode(429).setHeader("Retry-After", "77");
        }
        if (ending == Ending.KEY_REFUSED) {
            return json("{\"error\":{\"message\":\"no\",\"code\":\"invalid_api_key\"}}").setResponseCode(401);
        }
        if (path.endsWith("/chat/completions")) {
            return streamed ? serverSentEvents(openAiEvents()) : json(openAi());
        }
        if (path.endsWith("/api/chat")) {
            return streamed ? text("application/x-ndjson", ollamaLines().map(line -> line + "\n").collect(Collectors.joining())) : json(ollama());
        }
        if (path.endsWith(":streamGenerateContent")) {
            return serverSentEvents(geminiEvents());
        }
        if (path.endsWith(":generateContent")) {
            return json(gemini(geminiReason()));
        }
        if (path.endsWith("/invoke-with-response-stream")) {
            return eventStream(claudeEvents(forcedJson).map(event -> frame("chunk", "{\"bytes\":\""
                    + Base64.getEncoder().encodeToString(event.getBytes(StandardCharsets.UTF_8)) + "\"}")));
        }
        if (path.endsWith(":streamRawPredict") || path.endsWith("/messages") && streamed) {
            return serverSentEvents(claudeEvents(forcedJson));
        }
        if (path.endsWith("/messages") || path.endsWith(":rawPredict") || path.endsWith("/invoke")) {
            return json(claude(forcedJson));
        }
        if (path.endsWith("/converse")) {
            return json(converse());
        }
        if (path.endsWith("/converse-stream")) {
            return eventStream(converseFrames());
        }
        return new MockResponse().setResponseCode(404).setBody("no stand-in for " + path);
    }

    /** What the provider says at the end of the stream, after the text: nothing when it is cut short. */
    private Stream<String> closing(String error, String... wellFormed) {
        return switch (ending) {
            case ERROR_IN_THE_STREAM -> Stream.of(error);
            case CUT_SHORT -> Stream.empty();
            default -> Stream.of(wellFormed);
        };
    }

    private String reason(String tokenLimit, String contentFilter) {
        return ending == Ending.CONTENT_FILTER ? contentFilter : tokenLimit;
    }

    private static MockResponse serverSentEvents(Stream<String> events) {
        return text("text/event-stream", events.map(event -> "data: " + event + "\n\n").collect(Collectors.joining()));
    }

    private static final String OPENAI_ERROR = "{\"error\":{\"message\":\"it broke\",\"code\":\"context_length_exceeded\"}}";
    private static final String OPENAI_USAGE = "\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":500,\"total_tokens\":1500}}";

    private String openAi() {
        return "{\"id\":\"c1\",\"object\":\"chat.completion\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                        + "\"content\":\"" + TEXT + "\"},\"finish_reason\":\"" + reason("length", "content_filter") + "\"}]," + OPENAI_USAGE;
    }

    private Stream<String> openAiEvents() {
        return Stream.concat(Stream.of(openAiChunk("{\"content\":\"" + TEXT + "\"}", "null")), closing(OPENAI_ERROR,
                openAiChunk("{}", "\"" + reason("length", "content_filter") + "\""),
                "{\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[]," + OPENAI_USAGE,
                "[DONE]"));
    }

    private static String openAiChunk(String delta, String finishReason) {
        return "{\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\",\"choices\":[{\"index\":0,\"delta\":"
                + delta + ",\"finish_reason\":" + finishReason + "}]}";
    }

    private static final String OLLAMA_ERROR = "{\"error\":\"it broke\"}";
    private static final String OLLAMA_END = ",\"done\":true,\"done_reason\":\"length\",\"prompt_eval_count\":1000,\"eval_count\":500}";

    private String ollama() {
        return "{\"model\":\"m\",\"message\":{\"role\":\"assistant\",\"content\":\"" + TEXT + "\"}" + OLLAMA_END;
    }

    private Stream<String> ollamaLines() {
        return Stream.concat(Stream.of("{\"model\":\"m\",\"message\":{\"role\":\"assistant\",\"content\":\"" + TEXT + "\"},\"done\":false}"),
                closing(OLLAMA_ERROR, "{\"model\":\"m\",\"message\":{\"role\":\"assistant\",\"content\":\"\"}" + OLLAMA_END));
    }

    private static final String GEMINI_ERROR = "{\"error\":{\"code\":400,\"message\":\"it broke\",\"status\":\"INVALID_ARGUMENT\"}}";

    private String geminiReason() {
        return ",\"finishReason\":\"" + reason("MAX_TOKENS", "SAFETY") + "\"";
    }

    private Stream<String> geminiEvents() {
        return Stream.concat(Stream.of(gemini("")), closing(GEMINI_ERROR, gemini(geminiReason()).replace(TEXT, "")));
    }

    private static String gemini(String finishReason) {
        return "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"" + TEXT + "\"}],\"role\":\"model\"}" + finishReason + ",\"index\":0}],"
                + "\"usageMetadata\":{\"promptTokenCount\":1000,\"candidatesTokenCount\":500,\"totalTokenCount\":1500}}";
    }

    private static final String CLAUDE_ERROR = "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"it broke\"}}";

    private String claudeReason() {
        return "\"stop_reason\":\"" + reason("max_tokens", "refusal") + "\"";
    }

    private static String jsonOutputTool(String input) {
        return "{\"type\":\"tool_use\",\"id\":\"toolu_1\",\"name\":\"aether_json_output\",\"input\":" + input + "}";
    }

    private String claude(boolean forcedJson) {
        String content = forcedJson ? jsonOutputTool(JSON) : "{\"type\":\"text\",\"text\":\"" + TEXT + "\"}";
        return "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"m\",\"content\":[" + content + "],"
                        + claudeReason() + ",\"usage\":{\"input_tokens\":1000,\"output_tokens\":500}}";
    }

    private Stream<String> claudeEvents(boolean forcedJson) {
        Stream<String> answer = forcedJson
                ? Stream.of("{\"type\":\"content_block_start\",\"index\":0,\"content_block\":" + jsonOutputTool("{}") + "}",
                        "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"input_json_delta\",\"partial_json\":\""
                                + JSON.replace("\"", "\\\"") + "\"}}")
                : Stream.of("{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"" + TEXT + "\"}}");
        Stream<String> start = Stream.of(
                "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"m\",\"content\":[],"
                        + "\"usage\":{\"input_tokens\":1000,\"output_tokens\":1}}}");
        return Stream.concat(Stream.concat(start, answer), closing(CLAUDE_ERROR,
                "{\"type\":\"message_delta\",\"delta\":{" + claudeReason() + "},\"usage\":{\"output_tokens\":500}}",
                "{\"type\":\"message_stop\"}"));
    }

    private static final String CONVERSE_USAGE = "\"usage\":{\"inputTokens\":1000,\"outputTokens\":500,\"totalTokens\":1500}}";

    private String converse() {
        return "{\"output\":{\"message\":{\"role\":\"assistant\",\"content\":[{\"text\":\"" + TEXT + "\"}]}},"
                        + "\"stopReason\":\"" + reason("max_tokens", "content_filtered") + "\"," + CONVERSE_USAGE;
    }

    private Stream<byte[]> converseFrames() {
        Stream<byte[]> text = Stream.of(frame("contentBlockDelta", "{\"contentBlockIndex\":0,\"delta\":{\"text\":\"" + TEXT + "\"}}"));
        return Stream.concat(text, switch (ending) {
            case ERROR_IN_THE_STREAM -> Stream.of(exceptionFrame("validationException", "{\"message\":\"it broke\"}"));
            case CUT_SHORT -> Stream.empty();
            default -> Stream.of(frame("messageStop", "{\"stopReason\":\"" + reason("max_tokens", "content_filtered") + "\"}"),
                    frame("metadata", "{" + CONVERSE_USAGE));
        });
    }
}
