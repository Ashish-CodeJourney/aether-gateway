package com.aether.gateway.core.domain;

import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.ProviderResponse.ProviderError;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * Puts one streamed answer back together. It is filled in by one chunk
 * at a time, so its fields need no lock.
 */
final class StreamedAnswer {

    private static final Usage NOT_REPORTED = new Usage(0, 0, 0);

    private final StringBuilder text = new StringBuilder();
    private final SortedMap<Integer, ToolCallParts> toolCalls = new TreeMap<>();
    private final List<ThinkingBlock> thinking = new ArrayList<>();
    private final StringBuilder openThought = new StringBuilder();
    private String id;
    private String finishReason;
    private Usage usage;

    void add(StreamChunk chunk) {
        id = chunk.id() == null ? id : chunk.id();
        finishReason = chunk.finishReason() == null ? finishReason : chunk.finishReason();
        usage = chunk.usage() == null ? usage : chunk.usage();
        text.append(chunk.deltaContent() == null ? "" : chunk.deltaContent());
        chunk.toolCallDeltas().forEach(delta -> toolCalls.computeIfAbsent(delta.index(), index -> new ToolCallParts()).add(delta));
        if (chunk.thinkingDelta() != null) {
            think(chunk.thinkingDelta());
        }
    }

    /** What the call would have returned had it not been streamed. */
    @SuppressWarnings("deprecation")
    ProviderResponse whole(Optional<StreamAttribution> attribution) {
        if (toolCalls.values().stream().anyMatch(ToolCallParts::isNameless)) {
            return error("provider_invalid_response", "The stream held a tool call that does not name its tool", 502, true, attribution);
        }
        closeThought(null);
        ChatMessage message = new ChatMessage("assistant", text.toString(),
                toolCalls.values().stream().map(ToolCallParts::whole).toList(), null, null, thinking);
        ChatCompletionResponse response = new ChatCompletionResponse(id, "chat.completion", System.currentTimeMillis() / 1000,
                attribution.map(StreamAttribution::servedModel).orElse(null),
                List.of(new ChatCompletionChoice(0, message, finishReasonOrImplied())), usageOr(attribution));
        return attribution
                .map(served -> new Completion(response, served.servedByProvider(), served.attemptCount(), served.failoverChain(),
                        served.upstreamAttempts(), served.servedModel(), served.cacheHit(), served.ignoredParameters()))
                .orElseGet(() -> new Completion(response));
    }

    @SuppressWarnings("deprecation")
    static ProviderError error(String code, String message, int httpStatus, boolean retryable, Optional<StreamAttribution> attribution) {
        return attribution
                .map(served -> new ProviderError(code, message, httpStatus, retryable, served.attemptCount(), served.failoverChain(),
                        served.upstreamAttempts()))
                .orElseGet(() -> new ProviderError(code, message, httpStatus, retryable));
    }

    private String finishReasonOrImplied() {
        if (finishReason != null) {
            return finishReason;
        }
        return toolCalls.isEmpty() ? "stop" : "tool_calls";
    }

    private Usage usageOr(Optional<StreamAttribution> attribution) {
        return usage != null ? usage : attribution.flatMap(StreamAttribution::usage).orElse(NOT_REPORTED);
    }

    /** A thought arrives as pieces of text and is closed by its signature; a redacted one arrives whole. */
    private void think(ThinkingBlock delta) {
        if (delta.isRedacted()) {
            closeThought(null);
            thinking.add(delta);
            return;
        }
        openThought.append(delta.thinking() == null ? "" : delta.thinking());
        if (delta.signature() != null) {
            closeThought(delta.signature());
        }
    }

    private void closeThought(String signature) {
        if (!openThought.isEmpty() || signature != null) {
            thinking.add(ThinkingBlock.thinking(openThought.toString(), signature));
            openThought.setLength(0);
        }
    }

    private static final class ToolCallParts {
        private final StringBuilder arguments = new StringBuilder();
        private String callId;
        private String functionName;

        private void add(ToolCallDelta delta) {
            callId = isAbsent(callId) ? delta.id() : callId;
            functionName = isAbsent(functionName) ? delta.functionName() : functionName;
            arguments.append(delta.argumentsFragment() == null ? "" : delta.argumentsFragment());
        }

        private boolean isNameless() {
            return isAbsent(functionName);
        }

        private ToolCall whole() {
            return new ToolCall(callId, "function", functionName, arguments.isEmpty() ? null : arguments.toString());
        }

        private static boolean isAbsent(String value) {
            return value == null || value.isBlank();
        }
    }
}
