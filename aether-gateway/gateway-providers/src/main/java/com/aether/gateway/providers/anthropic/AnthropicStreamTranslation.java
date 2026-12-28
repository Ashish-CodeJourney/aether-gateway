package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicError;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicStreamEvent;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicUsage;
import com.aether.gateway.providers.ReportedErrors;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class AnthropicStreamTranslation {

    /** Not one of Anthropic's: it marks where the events ran out. */
    private static final WireAnthropicStreamEvent END_OF_STREAM = new WireAnthropicStreamEvent("end_of_stream", null, null, null, null, null);

    private AnthropicStreamTranslation() {
    }

    public static Flux<StreamChunk> chunks(Flux<WireAnthropicStreamEvent> events, String responseId) {
        return events
                .concatWith(Mono.just(END_OF_STREAM))
                .scan(State.initial(responseId), State::next)
                .mapNotNull(State::emitted);
    }

    /**
     * Claude reports a failure after its 200 as an {@code error} event.
     * It is given the HTTP status Anthropic documents for that error
     * type, so it is retried and failed over by the same rule as a
     * failure reported up front; a type this code does not know is
     * treated as a server error.
     */
    static ProviderStreamException failureOf(WireAnthropicError error) {
        String type = error == null || error.type() == null ? "error" : error.type();
        String message = error == null || error.message() == null ? "" : error.message();
        return UpstreamFailure.httpStatus(ReportedErrors.statusNamed(type), type + ": " + message).asStreamException();
    }

    private record State(
            String responseId,
            int nextIndex,
            Map<Integer, Integer> toolOrdinals,
            String stopReason,
            WireAnthropicUsage usage,
            StreamChunk emitted,
            Integer jsonOutputIndex) {

        static State initial(String responseId) {
            return new State(responseId, 0, Map.of(), null, WireAnthropicUsage.NONE, null, null);
        }

        State next(WireAnthropicStreamEvent event) {
            AnthropicMessages.requireNotBlocked(null, null, event.guardrailAction());
            return switch (event.type()) {
                case "message_start" -> event.message() != null && event.message().usage() != null
                        ? withUsage(event.message().usage()).silent()
                        : silent();
                case "content_block_start" -> contentBlockStart(event);
                case "content_block_delta" -> emit(contentDelta(event));
                case "message_delta" -> messageDelta(event);
                case "message_stop" -> finished();
                case "end_of_stream" -> stopReason == null ? silent() : finished();
                case "error" -> throw failureOf(event.error());
                default -> silent();
            };
        }

        /** The stop reason is spent with the last chunk, so the end of the events does not produce a second one. */
        private State finished() {
            return new State(responseId, nextIndex + 1, toolOrdinals, null, usage, new StreamChunk(
                    responseId, nextIndex, "", true, List.of(),
                    jsonOutputIndex != null ? "stop" : AnthropicMessages.mapStopReason(stopReason), streamedUsage()), jsonOutputIndex);
        }

        private State silent() {
            return new State(responseId, nextIndex, toolOrdinals, stopReason, usage, null, jsonOutputIndex);
        }

        private State emit(StreamChunk chunk) {
            return new State(responseId, nextIndex + 1, toolOrdinals, stopReason, usage, chunk, jsonOutputIndex);
        }

        private State withUsage(WireAnthropicUsage latest) {
            return new State(responseId, nextIndex, toolOrdinals, stopReason, this.usage.overlaidWith(latest), emitted, jsonOutputIndex);
        }

        private State messageDelta(WireAnthropicStreamEvent event) {
            if (event.delta() != null) {
                AnthropicMessages.requireNotBlocked(event.delta().stopReason(), event.delta().stopDetails(), null);
            }
            String reason = event.delta() != null && event.delta().stopReason() != null ? event.delta().stopReason() : stopReason;
            State withReason = new State(responseId, nextIndex, toolOrdinals, reason, usage, null, jsonOutputIndex);
            return event.usage() != null ? withReason.withUsage(event.usage()) : withReason;
        }

        private State contentBlockStart(WireAnthropicStreamEvent event) {
            var block = event.contentBlock();
            if (block != null && "redacted_thinking".equals(block.type())) {
                return emit(StreamChunk.thinking(responseId, nextIndex, ThinkingBlock.redacted(block.data())));
            }
            return toolUseStart(event);
        }

        private State toolUseStart(WireAnthropicStreamEvent event) {
            var block = event.contentBlock();
            if (block == null || !"tool_use".equals(block.type())) {
                return silent();
            }
            if (AnthropicMessages.JSON_OUTPUT_TOOL.equals(block.name())) {
                return new State(responseId, nextIndex, toolOrdinals, stopReason, usage, null, event.index());
            }
            int ordinal = toolOrdinals.size();
            var ordinals = new HashMap<>(toolOrdinals);
            ordinals.put(event.index(), ordinal);
            var delta = new ToolCallDelta(ordinal, block.id(), block.name(), "");
            return new State(responseId, nextIndex + 1, Map.copyOf(ordinals), stopReason, usage,
                    new StreamChunk(responseId, nextIndex, "", false, List.of(delta), null), jsonOutputIndex);
        }

        private StreamChunk contentDelta(WireAnthropicStreamEvent event) {
            var delta = event.delta();
            if (delta != null && (delta.thinking() != null || delta.signature() != null)) {
                return StreamChunk.thinking(responseId, nextIndex, ThinkingBlock.thinking(delta.thinking(), delta.signature()));
            }
            if (delta != null && delta.partialJson() != null && Integer.valueOf(event.index()).equals(jsonOutputIndex)) {
                return new StreamChunk(responseId, nextIndex, delta.partialJson(), false);
            }
            if (delta != null && delta.partialJson() != null && toolOrdinals.containsKey(event.index())) {
                var fragment = new ToolCallDelta(toolOrdinals.get(event.index()), null, null, delta.partialJson());
                return new StreamChunk(responseId, nextIndex, "", false, List.of(fragment), null);
            }
            String text = delta != null && delta.text() != null ? delta.text() : "";
            return new StreamChunk(responseId, nextIndex, text, false);
        }

        private Usage streamedUsage() {
            return usage.isEmpty() ? null : usage.toUsage();
        }
    }
}
