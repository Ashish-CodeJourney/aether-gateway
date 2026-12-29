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

    private static final int BAD_GATEWAY = 502;
    private static final Usage NOT_REPORTED = new Usage(0, 0, 0);

    private final StringBuilder text = new StringBuilder();
    private final ToolCallNumbering numbering = new ToolCallNumbering();
    private final SortedMap<Integer, ToolCallParts> toolCalls = new TreeMap<>();
    private final List<ThinkingBlock> thinking = new ArrayList<>();
    private final StringBuilder openThought = new StringBuilder();
    private String id;
    private String finishReason;
    private Usage usage;
    private boolean complete;

    void add(StreamChunk chunk) {
        complete = complete || chunk.last();
        id = chunk.id() == null ? id : chunk.id();
        finishReason = chunk.finishReason() == null ? finishReason : chunk.finishReason();
        usage = chunk.usage() == null ? usage : chunk.usage();
        text.append(chunk.deltaContent() == null ? "" : chunk.deltaContent());
        chunk.toolCallDeltas().stream().map(numbering::numbered).forEach(delta -> toolCalls.computeIfAbsent(delta.index(), index -> new ToolCallParts()).add(delta));
        if (chunk.thinkingDelta() != null) {
            think(chunk.thinkingDelta());
        }
    }

    /** Whether the chunk marked last has arrived: there is no more to come, usage included. */
    boolean isComplete() {
        return complete;
    }

    /**
     * Whether nothing of what the model said is missing. That is so from
     * the finish reason on, though the usage may still follow it. A
     * stream that merely stops has said neither.
     */
    boolean hasEnded() {
        return complete || finishReason != null;
    }

    /** What the call would have returned had it not been streamed. */
    ProviderResponse whole(Optional<StreamAttribution> attribution) {
        return whatIsWrong().<ProviderResponse>map(failure -> error(failure.withUsage(Optional.ofNullable(usage)), attribution)).orElseGet(() -> completion(attribution));
    }

    private Optional<UpstreamFailure> whatIsWrong() {
        if (!hasEnded()) {
            return Optional.of(UpstreamFailure.connectionLost("The provider's stream ended before the answer was complete"));
        }
        if (toolCalls.values().stream().anyMatch(ToolCallParts::isNameless)) {
            return Optional.of(UpstreamFailure.invalidResponse("The stream held a tool call that does not name its tool"));
        }
        return toolCalls.values().stream().filter(ToolCallParts::isCutShort).findFirst().map(call -> cutShort(call.functionName));
    }

    /** The same request would reach the same token limit, so that failure is not worth a retry. */
    private UpstreamFailure cutShort(String tool) {
        String message = "The arguments of the call to tool '" + tool + "' are not complete JSON";
        return "length".equals(finishReason)
                ? new UpstreamFailure(BAD_GATEWAY, UpstreamFailure.INVALID_RESPONSE, message + ": the answer reached its token limit", false)
                : UpstreamFailure.invalidResponse(message);
    }

    @SuppressWarnings("deprecation")
    private Completion completion(Optional<StreamAttribution> attribution) {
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

    /** The failure as the call would have returned it had it not been streamed, with the route it took. */
    static ProviderError error(UpstreamFailure failure, Optional<StreamAttribution> attribution) {
        ProviderError error = failure.asProviderError();
        return attribution
                .map(route -> new ProviderError(error.errorCode(), error.message(), error.httpStatus(), error.retryable(), route.attemptCount(),
                        route.failoverChain(), route.upstreamAttempts(), error.retryAfter(), error.usage(), error.providerCode(), route.endedBy()))
                .orElse(error);
    }

    /** An adapter may leave the reason out of its last chunk. */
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

        private boolean isCutShort() {
            return !hasNoArguments() && !JsonText.isJson(arguments.toString());
        }

        private boolean hasNoArguments() {
            return arguments.toString().isBlank();
        }

        private ToolCall whole() {
            return new ToolCall(callId, "function", functionName, hasNoArguments() ? null : arguments.toString());
        }

        private static boolean isAbsent(String value) {
            return value == null || value.isBlank();
        }
    }
}
