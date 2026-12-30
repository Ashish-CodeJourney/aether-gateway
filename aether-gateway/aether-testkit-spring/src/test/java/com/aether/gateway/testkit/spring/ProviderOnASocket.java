package com.aether.gateway.testkit.spring;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.UnaryOperator;

/** A provider that speaks the OpenAI chat API on a local port, to record from. Closed, nothing answers there any more. */
final class ProviderOnASocket implements AutoCloseable {

    record Received(String authorization, String body) {
    }

    private final MockWebServer server = new MockWebServer();
    private final List<Received> received = new CopyOnWriteArrayList<>();

    /** Answers every request with what {@code answer} makes of its body. A body that starts with {@code data:} is sent as an event stream. */
    ProviderOnASocket(UnaryOperator<String> answer) {
        server.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String body = request.getBody().readUtf8();
                received.add(new Received(request.getHeader("Authorization"), body));
                String reply = answer.apply(body);
                return new MockResponse().setHeader("Content-Type", reply.startsWith("data:") ? "text/event-stream" : "application/json").setBody(reply);
            }
        });
        try {
            server.start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    String baseUrl() {
        return "http://localhost:" + server.getPort() + "/v1";
    }

    List<Received> received() {
        return List.copyOf(received);
    }

    @Override
    public void close() throws IOException {
        server.shutdown();
    }

    static String text(String content) {
        return completion("{\"role\":\"assistant\",\"content\":\"" + content + "\"}", "stop");
    }

    static String toolCall(String function, String argumentsInJson) {
        return completion("{\"role\":\"assistant\",\"content\":null,\"tool_calls\":[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\""
                + function + "\",\"arguments\":\"" + argumentsInJson.replace("\"", "\\\"") + "\"}}]}", "tool_calls");
    }

    static String streamed(String... pieces) {
        StringBuilder events = new StringBuilder();
        for (String piece : pieces) {
            events.append(event("{\"content\":\"" + piece + "\"}", "null", "null"));
        }
        return events.append(event("{}", "\"stop\"", "{\"prompt_tokens\":11,\"completion_tokens\":7,\"total_tokens\":18}")).append("data: [DONE]\n\n").toString();
    }

    static String streamedToolCall(String function, String argumentsInJson, String... textBefore) {
        StringBuilder events = new StringBuilder();
        for (String piece : textBefore) {
            events.append(event("{\"content\":\"" + piece + "\"}", "null", "null"));
        }
        return events.append(event("{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"" + function
                        + "\",\"arguments\":\"" + argumentsInJson.replace("\"", "\\\"") + "\"}}]}", "null", "null"))
                .append(event("{}", "\"tool_calls\"", "null")).append("data: [DONE]\n\n").toString();
    }

    private static String completion(String message, String finishReason) {
        return "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"created\":1700000000,\"model\":\"gpt-5-mini-2026-01-01\",\"choices\":[{\"index\":0,"
                + "\"message\":" + message + ",\"finish_reason\":\"" + finishReason + "\"}],"
                + "\"usage\":{\"prompt_tokens\":11,\"completion_tokens\":7,\"total_tokens\":18}}";
    }

    private static String event(String delta, String finishReason, String usage) {
        return "data: {\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1700000000,\"model\":\"gpt-5-mini-2026-01-01\","
                + "\"choices\":[{\"index\":0,\"delta\":" + delta + ",\"finish_reason\":" + finishReason + "}],\"usage\":" + usage + "}\n\n";
    }
}
