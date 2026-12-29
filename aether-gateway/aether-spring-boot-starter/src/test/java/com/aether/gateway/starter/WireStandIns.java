package com.aether.gateway.starter;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import okio.Buffer;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.CRC32;

/**
 * One stand-in server for every provider API the built-in types speak,
 * told apart by the path each adapter calls. Every answer uses
 * {@value #PROMPT_TOKENS} prompt and {@value #COMPLETION_TOKENS}
 * completion tokens, and where the API names a model it names a dated
 * snapshot, as the real ones do. An OpenAI-style stream carries usage only
 * when the request asked for it.
 */
final class WireStandIns extends Dispatcher {

    static final int PROMPT_TOKENS = 1_000;
    static final int COMPLETION_TOKENS = 500;
    static final String REPORTED_MODEL = "a-dated-snapshot-2026-01-01";

    @Override
    public MockResponse dispatch(RecordedRequest request) {
        String path = request.getRequestUrl().encodedPath();
        String body = request.getBody().readUtf8();
        if (path.endsWith("/service-accounts/default/token")) {
            return json("{\"access_token\":\"ya29.token\",\"expires_in\":3600,\"token_type\":\"Bearer\"}");
        }
        if (path.endsWith("/chat/completions")) {
            return body.contains("\"stream\":true") ? openAiStream(body.contains("\"include_usage\":true")) : json(OPENAI);
        }
        if (path.endsWith("/api/chat")) {
            return body.contains("\"stream\":true") ? text("application/x-ndjson", OLLAMA_STREAM) : json(OLLAMA);
        }
        if (path.endsWith(":streamGenerateContent")) {
            return text("text/event-stream", "data: " + GEMINI + "\n\n");
        }
        if (path.endsWith(":generateContent")) {
            return json(GEMINI);
        }
        if (path.endsWith("/messages")) {
            return body.contains("\"stream\":true") ? claudeEvents() : json(CLAUDE);
        }
        if (path.endsWith(":streamRawPredict")) {
            return claudeEvents();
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
            return eventStream(Stream.of(
                    frame("messageStart", "{\"role\":\"assistant\"}"),
                    frame("contentBlockDelta", "{\"contentBlockIndex\":0,\"delta\":{\"text\":\"Hello\"}}"),
                    frame("messageStop", "{\"stopReason\":\"end_turn\"}"),
                    frame("metadata", "{\"usage\":{\"inputTokens\":1000,\"outputTokens\":500,\"totalTokens\":1500}}")));
        }
        return new MockResponse().setResponseCode(404).setBody("no stand-in for " + path);
    }

    private static final String OPENAI = """
            {"id":"c1","object":"chat.completion","created":1,"model":"%s",
             "choices":[{"index":0,"message":{"role":"assistant","content":"Hello"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":1000,"completion_tokens":500,"total_tokens":1500}}""".formatted(REPORTED_MODEL);

    private static final String OLLAMA = """
            {"model":"%s","created_at":"2026-01-01T00:00:00Z","message":{"role":"assistant","content":"Hello"},"done":true,\
            "done_reason":"stop","prompt_eval_count":1000,"eval_count":500}
            """.formatted(REPORTED_MODEL);

    private static final String OLLAMA_STREAM = """
            {"model":"%1$s","created_at":"2026-01-01T00:00:00Z","message":{"role":"assistant","content":"Hello"},"done":false}
            {"model":"%1$s","created_at":"2026-01-01T00:00:00Z","message":{"role":"assistant","content":""},"done":true,\
            "done_reason":"stop","prompt_eval_count":1000,"eval_count":500}
            """.formatted(REPORTED_MODEL);

    private static final String GEMINI = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Hello\"}],\"role\":\"model\"},"
            + "\"finishReason\":\"STOP\",\"index\":0}],"
            + "\"usageMetadata\":{\"promptTokenCount\":1000,\"candidatesTokenCount\":500,\"totalTokenCount\":1500}}";

    private static final String CLAUDE = """
            {"id":"msg_1","type":"message","role":"assistant","model":"%s","content":[{"type":"text","text":"Hello"}],
             "stop_reason":"end_turn","usage":{"input_tokens":1000,"output_tokens":500}}""".formatted(REPORTED_MODEL);

    private static final String[] CLAUDE_EVENTS = {
            "{\"type\":\"message_start\",\"message\":{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\""
                    + REPORTED_MODEL + "\",\"content\":[],\"usage\":{\"input_tokens\":1000,\"output_tokens\":1}}}",
            "{\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Hello\"}}",
            "{\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"end_turn\"},\"usage\":{\"output_tokens\":500}}",
            "{\"type\":\"message_stop\"}"};

    private static final String CONVERSE = """
            {"output":{"message":{"role":"assistant","content":[{"text":"Hello"}]}},"stopReason":"end_turn",
             "usage":{"inputTokens":1000,"outputTokens":500,"totalTokens":1500}}""";

    private static MockResponse openAiStream(boolean usageAskedFor) {
        String chunk = "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"" + REPORTED_MODEL + "\",%s}\n\n";
        return text("text/event-stream",
                chunk.formatted("\"choices\":[{\"index\":0,\"delta\":{\"content\":\"Hello\"},\"finish_reason\":null}]")
                        + chunk.formatted("\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]")
                        + (usageAskedFor ? chunk.formatted("\"choices\":[],\"usage\":{\"prompt_tokens\":1000,\"completion_tokens\":500,\"total_tokens\":1500}") : "")
                        + "data: [DONE]\n\n");
    }

    private static MockResponse claudeEvents() {
        StringBuilder events = new StringBuilder();
        Stream.of(CLAUDE_EVENTS).forEach(event -> events.append("data: ").append(event).append("\n\n"));
        return text("text/event-stream", events.toString());
    }

    static MockResponse json(String body) {
        return text("application/json", body);
    }

    static MockResponse text(String contentType, String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", contentType).setBody(body);
    }

    static MockResponse eventStream(Stream<byte[]> frames) {
        Buffer body = new Buffer();
        frames.forEach(body::write);
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/vnd.amazon.eventstream").setBody(body);
    }

    /** One message of AWS's binary event stream: lengths, their checksum, the headers, the payload and the checksum of it all. */
    static byte[] frame(String eventType, String json) {
        return frame(Map.of(":message-type", "event", ":event-type", eventType, ":content-type", "application/json"), json);
    }

    static byte[] exceptionFrame(String exceptionType, String json) {
        return frame(Map.of(":message-type", "exception", ":exception-type", exceptionType, ":content-type", "application/json"), json);
    }

    private static byte[] frame(Map<String, String> named, String json) {
        ByteArrayOutputStream headers = new ByteArrayOutputStream();
        named.forEach((name, value) -> {
            headers.write(name.length());
            headers.writeBytes(name.getBytes(StandardCharsets.UTF_8));
            headers.write(7);
            headers.write(0);
            headers.write(value.length());
            headers.writeBytes(value.getBytes(StandardCharsets.UTF_8));
        });
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        int total = 16 + headers.size() + payload.length;
        ByteBuffer frame = ByteBuffer.allocate(total).putInt(total).putInt(headers.size());
        frame.putInt(checksum(frame.array(), 8)).put(headers.toByteArray()).put(payload);
        return frame.putInt(checksum(frame.array(), total - 4)).array();
    }

    private static int checksum(byte[] bytes, int length) {
        CRC32 crc = new CRC32();
        crc.update(bytes, 0, length);
        return (int) crc.getValue();
    }
}
