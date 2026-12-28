package com.aether.gateway.springai;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.Flow;

/**
 * Aether's stream of chunks as Spring AI's stream of responses, one
 * response per chunk that has something to say, as it arrives.
 *
 * <p>Text is passed on at once. A tool call is not: the gateway streams
 * it as fragments of its JSON arguments, and Spring AI has no partial
 * tool call - its aggregator and tool-calling advisor treat every tool
 * call they see as whole. So the fragments are collected and the whole
 * calls are emitted once, with the chunk that ends the stream.
 */
final class ChatStreams {

    private static final String STOP = "stop";
    private static final String TOOL_CALLS = "tool_calls";

    private ChatStreams() {
    }

    static Flux<ChatResponse> from(Flow.Publisher<StreamChunk> routed) {
        Assembly assembly = new Assembly(routed);
        return JdkFlowAdapter.flowPublisherToFlux(routed)
                .<ChatResponse>handle((chunk, sink) -> assembly.next(chunk).ifPresent(sink::next))
                .concatWith(Mono.defer(() -> Mono.justOrEmpty(assembly.remainder())))
                .onErrorMap(ProviderStreamException.class, failure -> Failures.from(assembly.errorOf(failure), failure));
    }

    /** The state of one subscription; chunks of one stream arrive one at a time. */
    private static final class Assembly {

        private final Flow.Publisher<StreamChunk> routed;
        private final SortedMap<Integer, PartialToolCall> toolCalls = new TreeMap<>();
        private String responseId = "";
        private boolean ended;

        private Assembly(Flow.Publisher<StreamChunk> routed) {
            this.routed = routed;
        }

        private Optional<ChatResponse> next(StreamChunk chunk) {
            responseId = chunk.id() == null ? responseId : chunk.id();
            chunk.toolCallDeltas().forEach(delta -> toolCalls.merge(delta.index(), PartialToolCall.startingWith(delta), PartialToolCall::followedBy));
            if (chunk.last()) {
                ended = true;
                return Optional.of(response(chunk.deltaContent(), wholeToolCalls(), finishReasonOf(chunk), chunk.usage()));
            }
            boolean nothingToSay = (chunk.deltaContent() == null || chunk.deltaContent().isEmpty()) && chunk.usage() == null;
            return nothingToSay ? Optional.empty() : Optional.of(response(chunk.deltaContent(), List.of(), null, chunk.usage()));
        }

        private Optional<ChatResponse> remainder() {
            return ended || toolCalls.isEmpty() ? Optional.empty() : Optional.of(response("", wholeToolCalls(), TOOL_CALLS, null));
        }

        @SuppressWarnings("deprecation")
        private ProviderResponse.ProviderError errorOf(ProviderStreamException failure) {
            Optional<StreamAttribution> attribution = attribution();
            return new ProviderResponse.ProviderError(failure.errorCode(), failure.getMessage(), failure.httpStatus(), failure.retryable(),
                    attribution.map(StreamAttribution::attemptCount).orElse(1),
                    attribution.map(StreamAttribution::failoverChain).orElse(List.of()),
                    attribution.map(StreamAttribution::upstreamAttempts).orElse(1), failure.retryAfter())
                    .withEndedBy(attribution.flatMap(StreamAttribution::endedBy));
        }

        private String finishReasonOf(StreamChunk last) {
            if (last.finishReason() != null) {
                return last.finishReason();
            }
            return toolCalls.isEmpty() ? STOP : TOOL_CALLS;
        }

        private List<AssistantMessage.ToolCall> wholeToolCalls() {
            return toolCalls.values().stream().map(PartialToolCall::whole).toList();
        }

        private ChatResponse response(String text, List<AssistantMessage.ToolCall> calls, String finishReason, Usage usage) {
            AssistantMessage message = AssistantMessage.builder().content(text == null ? "" : text).toolCalls(calls).build();
            ChatGenerationMetadata generation = finishReason == null
                    ? ChatGenerationMetadata.NULL
                    : ChatGenerationMetadata.builder().finishReason(finishReason).build();
            ChatResponseMetadata.Builder metadata = ChatResponseMetadata.builder().id(responseId);
            attribution().ifPresent(served -> metadata
                    .keyValue(AetherMetadata.PROVIDER, served.servedByProvider())
                    .keyValue(AetherMetadata.MODEL, served.servedModel())
                    .keyValue(AetherMetadata.CACHE_HIT, served.cacheHit())
                    .keyValue(AetherMetadata.ATTEMPTS, served.upstreamAttempts())
                    .keyValue(AetherMetadata.FAILOVER_CHAIN, served.failoverChain())
                    .keyValue(AetherMetadata.IGNORED_PARAMETERS, RequestParameter.wireNames(served.ignoredParameters())));
            if (usage != null) {
                metadata.usage(ChatResponses.usage(usage));
            }
            return new ChatResponse(List.of(new Generation(message, generation)), metadata.build());
        }

        private Optional<StreamAttribution> attribution() {
            return AttributedStream.attributionOf(routed);
        }
    }

    private record PartialToolCall(String id, String functionName, String arguments) {

        private static PartialToolCall startingWith(ToolCallDelta delta) {
            return new PartialToolCall(delta.id(), delta.functionName(), delta.argumentsFragment() == null ? "" : delta.argumentsFragment());
        }

        private PartialToolCall followedBy(PartialToolCall later) {
            return new PartialToolCall(
                    id != null ? id : later.id, functionName != null ? functionName : later.functionName, arguments + later.arguments);
        }

        private AssistantMessage.ToolCall whole() {
            return new AssistantMessage.ToolCall(id, "function", functionName, arguments.isEmpty() ? "{}" : arguments);
        }
    }
}
