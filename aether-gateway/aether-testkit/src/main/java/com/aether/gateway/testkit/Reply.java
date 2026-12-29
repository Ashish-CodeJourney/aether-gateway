package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.Usage;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * A successful answer for a {@link MockLlm} to give. Unless stated, the
 * finish reason is {@code stop} ({@code tool_calls} when the reply calls
 * a tool), the model is the one the request asked for, and token usage is
 * estimated at four characters per token. Instances are immutable; every
 * modifier returns a new one.
 */
public final class Reply {

    private record ToolRequest(String functionName, String argumentsJson) {
    }

    private final String text;
    private final List<ToolRequest> toolRequests;
    private final Optional<Usage> usage;
    private final Optional<String> finishReason;
    private final Optional<String> model;
    private final Duration latency;
    private final Optional<Streaming> streaming;

    private Reply(String text, List<ToolRequest> toolRequests, Optional<Usage> usage, Optional<String> finishReason,
                  Optional<String> model, Duration latency, Optional<Streaming> streaming) {
        this.text = text;
        this.toolRequests = toolRequests;
        this.usage = usage;
        this.finishReason = finishReason;
        this.model = model;
        this.latency = latency;
        this.streaming = streaming;
    }

    /** An assistant message with this text. */
    public static Reply text(String text) {
        if (text == null) {
            throw new IllegalArgumentException("reply text must not be null");
        }
        return new Reply(text, List.of(), Optional.empty(), Optional.empty(), Optional.empty(), Duration.ZERO, Optional.empty());
    }

    /** An assistant turn that asks for one tool call and says nothing. {@code argumentsJson} is passed through as is. */
    public static Reply toolCall(String functionName, String argumentsJson) {
        return text("").andToolCall(functionName, argumentsJson);
    }

    /** Adds a tool call to the reply. Calls get the ids {@code call_1}, {@code call_2}, ... in the order added. */
    public Reply andToolCall(String functionName, String argumentsJson) {
        List<ToolRequest> extended = Stream.concat(toolRequests.stream(), Stream.of(new ToolRequest(functionName, argumentsJson))).toList();
        return new Reply(text, extended, usage, finishReason, model, latency, streaming);
    }

    /** The token usage the provider reports. */
    public Reply usage(int promptTokens, int completionTokens) {
        return usage(Usage.of(promptTokens, completionTokens));
    }

    /** The token usage the provider reports, including prompt-cache tokens. */
    public Reply usage(Usage reported) {
        return new Reply(text, toolRequests, Optional.of(reported), finishReason, model, latency, streaming);
    }

    /**
     * The finish reason, for example {@code length}. An answer that a
     * provider's filter blocked does not reach an application as a reply:
     * simulate it with {@link Failure#contentFiltered()}.
     */
    public Reply finishReason(String reason) {
        return new Reply(text, toolRequests, usage, Optional.of(reason), model, latency, streaming);
    }

    /** The model name the provider reports, when it differs from the one requested. */
    public Reply model(String reportedModel) {
        return new Reply(text, toolRequests, usage, finishReason, Optional.of(reportedModel), latency, streaming);
    }

    /** Time that passes on the virtual clock before the reply (before its first chunk, when streamed). */
    public Reply after(Duration delay) {
        return new Reply(text, toolRequests, usage, finishReason, model, Durations.requireNotNegative(delay, "a delay"), streaming);
    }

    /** How this reply is chunked and paced when it is streamed. */
    public Reply streamedAs(Streaming delivery) {
        return new Reply(text, toolRequests, usage, finishReason, model, latency, Optional.of(delivery));
    }

    String text() {
        return text;
    }

    List<ToolCall> toolCalls() {
        return IntStream.range(0, toolRequests.size())
                .mapToObj(index -> new ToolCall(
                        "call_" + (index + 1), "function", toolRequests.get(index).functionName(), toolRequests.get(index).argumentsJson()))
                .toList();
    }

    Optional<Usage> usage() {
        return usage;
    }

    String finishReasonOrDefault() {
        return finishReason.orElse(toolRequests.isEmpty() ? "stop" : "tool_calls");
    }

    Optional<String> model() {
        return model;
    }

    Duration latency() {
        return latency;
    }

    Optional<Streaming> streaming() {
        return streaming;
    }

    String describe() {
        String tools = toolRequests.stream().map(ToolRequest::functionName).collect(Collectors.joining(", "));
        if (toolRequests.isEmpty()) {
            return "reply " + Text.quoted(text, 60);
        }
        return text.isEmpty() ? "tool call " + tools : "reply " + Text.quoted(text, 60) + " with tool call " + tools;
    }
}
