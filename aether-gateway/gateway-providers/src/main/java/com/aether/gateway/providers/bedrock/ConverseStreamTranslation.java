package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ToolCallDelta;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class ConverseStreamTranslation {

    private ConverseStreamTranslation() {
    }

    static Flux<StreamChunk> chunks(Flux<EventStreamDecoder.Message> messages, String responseId) {
        return messages
                .scan(State.initial(responseId), State::next)
                .mapNotNull(State::emitted);
    }

    private record State(String responseId, int nextIndex, Map<Integer, Integer> toolOrdinals, String stopReason, StreamChunk emitted) {

        static State initial(String responseId) {
            return new State(responseId, 0, Map.of(), null, null);
        }

        State next(EventStreamDecoder.Message message) {
            JsonNode event = ConverseTranslation.json().readTree(message.payload());
            return switch (message.headers().getOrDefault(":event-type", "")) {
                case "contentBlockStart" -> contentBlockStart(event);
                case "contentBlockDelta" -> contentBlockDelta(event);
                case "messageStop" -> new State(responseId, nextIndex, toolOrdinals, event.path("stopReason").asString(null), null);
                case "metadata" -> emit(new StreamChunk(responseId, nextIndex, "", true, List.of(),
                        ConverseTranslation.finishReason(stopReason), ConverseTranslation.usage(event.path("usage"))));
                default -> silent();
            };
        }

        private State silent() {
            return new State(responseId, nextIndex, toolOrdinals, stopReason, null);
        }

        private State emit(StreamChunk chunk) {
            return new State(responseId, nextIndex + 1, toolOrdinals, stopReason, chunk);
        }

        private State contentBlockStart(JsonNode event) {
            JsonNode toolUse = event.at("/start/toolUse");
            if (toolUse.isMissingNode()) {
                return silent();
            }
            int ordinal = toolOrdinals.size();
            var ordinals = new HashMap<>(toolOrdinals);
            ordinals.put(event.path("contentBlockIndex").asInt(), ordinal);
            var delta = new ToolCallDelta(ordinal, toolUse.path("toolUseId").asString(null), toolUse.path("name").asString(null), "");
            return new State(responseId, nextIndex + 1, Map.copyOf(ordinals), stopReason,
                    new StreamChunk(responseId, nextIndex, "", false, List.of(delta), null));
        }

        private State contentBlockDelta(JsonNode event) {
            JsonNode delta = event.path("delta");
            Integer ordinal = toolOrdinals.get(event.path("contentBlockIndex").asInt());
            if (delta.has("toolUse") && ordinal != null) {
                var fragment = new ToolCallDelta(ordinal, null, null, delta.at("/toolUse/input").asString(""));
                return emit(new StreamChunk(responseId, nextIndex, "", false, List.of(fragment), null));
            }
            if (delta.has("text")) {
                return emit(new StreamChunk(responseId, nextIndex, delta.get("text").asString(), false));
            }
            return silent();
        }
    }
}
