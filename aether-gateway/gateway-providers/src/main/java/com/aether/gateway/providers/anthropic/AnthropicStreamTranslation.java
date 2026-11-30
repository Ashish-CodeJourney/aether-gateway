package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicStreamEvent;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicUsage;
import reactor.core.publisher.Flux;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class AnthropicStreamTranslation {

    private AnthropicStreamTranslation() {
    }

    public static Flux<StreamChunk> chunks(Flux<WireAnthropicStreamEvent> events, String responseId) {
        return events
                .scan(State.initial(responseId), State::next)
                .mapNotNull(State::emitted);
    }

    private record State(
            String responseId,
            int nextIndex,
            Map<Integer, Integer> toolOrdinals,
            String stopReason,
            Integer inputTokens,
            Integer outputTokens,
            StreamChunk emitted) {

        static State initial(String responseId) {
            return new State(responseId, 0, Map.of(), null, null, null, null);
        }

        State next(WireAnthropicStreamEvent event) {
            return switch (event.type()) {
                case "message_start" -> event.message() != null && event.message().usage() != null
                        ? withUsage(event.message().usage()).silent()
                        : silent();
                case "content_block_start" -> toolUseStart(event);
                case "content_block_delta" -> emit(contentDelta(event));
                case "message_delta" -> messageDelta(event);
                case "message_stop" -> emit(new StreamChunk(
                        responseId, nextIndex, "", true, List.of(),
                        AnthropicMessages.mapStopReason(stopReason), streamedUsage()));
                default -> silent();
            };
        }

        private State silent() {
            return new State(responseId, nextIndex, toolOrdinals, stopReason, inputTokens, outputTokens, null);
        }

        private State emit(StreamChunk chunk) {
            return new State(responseId, nextIndex + 1, toolOrdinals, stopReason, inputTokens, outputTokens, chunk);
        }

        private State withUsage(WireAnthropicUsage usage) {
            return new State(responseId, nextIndex, toolOrdinals, stopReason,
                    usage.inputTokens() != null ? usage.inputTokens() : inputTokens,
                    usage.outputTokens() != null ? usage.outputTokens() : outputTokens,
                    emitted);
        }

        private State messageDelta(WireAnthropicStreamEvent event) {
            String reason = event.delta() != null && event.delta().stopReason() != null ? event.delta().stopReason() : stopReason;
            State withReason = new State(responseId, nextIndex, toolOrdinals, reason, inputTokens, outputTokens, null);
            return event.usage() != null ? withReason.withUsage(event.usage()) : withReason;
        }

        private State toolUseStart(WireAnthropicStreamEvent event) {
            var block = event.contentBlock();
            if (block == null || !"tool_use".equals(block.type())) {
                return silent();
            }
            int ordinal = toolOrdinals.size();
            var ordinals = new HashMap<>(toolOrdinals);
            ordinals.put(event.index(), ordinal);
            var delta = new ToolCallDelta(ordinal, block.id(), block.name(), "");
            return new State(responseId, nextIndex + 1, Map.copyOf(ordinals), stopReason, inputTokens, outputTokens,
                    new StreamChunk(responseId, nextIndex, "", false, List.of(delta), null));
        }

        private StreamChunk contentDelta(WireAnthropicStreamEvent event) {
            var delta = event.delta();
            if (delta != null && delta.partialJson() != null && toolOrdinals.containsKey(event.index())) {
                var fragment = new ToolCallDelta(toolOrdinals.get(event.index()), null, null, delta.partialJson());
                return new StreamChunk(responseId, nextIndex, "", false, List.of(fragment), null);
            }
            String text = delta != null && delta.text() != null ? delta.text() : "";
            return new StreamChunk(responseId, nextIndex, text, false);
        }

        private Usage streamedUsage() {
            if (inputTokens == null && outputTokens == null) {
                return null;
            }
            return Usage.of(inputTokens == null ? 0 : inputTokens, outputTokens == null ? 0 : outputTokens);
        }
    }
}
