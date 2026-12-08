package com.aether.gateway.proxy.web.anthropic;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.stream.Stream;

public final class AnthropicStreamTranslation {

    private static final ObjectMapper JSON = JsonMapper.builder().build();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final String DONE = "[DONE]";

    private AnthropicStreamTranslation() {
    }

    public record State(int nextIndex, boolean blockOpen, String finishReason, int inputTokens, int outputTokens, JsonNode aether) {
        static State initial() {
            return new State(0, false, null, 0, 0, null);
        }

        State withBlock(int index, boolean open) {
            return new State(index, open, finishReason, inputTokens, outputTokens, aether);
        }

        State withFinishReason(String reason) {
            return new State(nextIndex, blockOpen, reason, inputTokens, outputTokens, aether);
        }

        State withAether(JsonNode summary) {
            if (summary.isMissingNode() || summary.isNull()) {
                return this;
            }
            return new State(nextIndex, blockOpen, finishReason, inputTokens, outputTokens, summary);
        }

        State withUsage(JsonNode usage) {
            if (usage.isMissingNode() || usage.isNull()) {
                return this;
            }
            return new State(nextIndex, blockOpen, finishReason,
                    usage.path("prompt_tokens").asInt(inputTokens), usage.path("completion_tokens").asInt(outputTokens), aether);
        }

        int openIndex() {
            return nextIndex - 1;
        }
    }

    public record Step(State state, List<AnthropicSseEvent> events) {
    }

    public static Step start(String messageId, String model) {
        ObjectNode message = NODES.objectNode()
                .put("id", messageId)
                .put("type", "message")
                .put("role", "assistant")
                .put("model", model)
                .putNull("stop_reason")
                .putNull("stop_sequence");
        message.putArray("content");
        message.set("usage", NODES.objectNode().put("input_tokens", 0).put("output_tokens", 0));
        ObjectNode messageStart = typed("message_start");
        messageStart.set("message", message);
        return new Step(State.initial(), List.of(event(messageStart), event(typed("ping"))));
    }

    public static Step next(State state, String openAiData) {
        if (DONE.equals(openAiData)) {
            return finish(state);
        }
        JsonNode chunk = JSON.readTree(openAiData);
        if (chunk.has("error")) {
            return failure(state, chunk.get("error"));
        }
        JsonNode choice = chunk.path("choices").path(0);
        String finishReason = choice.path("finish_reason").asString(null);
        State withUsage = state.withUsage(chunk.path("usage")).withAether(chunk.path("aether"));
        State withFinish = finishReason == null ? withUsage : withUsage.withFinishReason(finishReason);
        Step afterText = textDelta(withFinish, choice.path("delta").path("content").asString(""));
        return choice.path("delta").path("tool_calls").valueStream()
                .reduce(afterText, AnthropicStreamTranslation::toolDelta, (a, b) -> b);
    }

    private static Step textDelta(State state, String text) {
        if (text.isEmpty()) {
            return new Step(state, List.of());
        }
        Step opened = state.blockOpen() ? new Step(state, List.of()) : open(state, NODES.objectNode().put("type", "text").put("text", ""));
        ObjectNode delta = NODES.objectNode().put("type", "text_delta").put("text", text);
        return append(opened, blockDelta(opened.state().openIndex(), delta));
    }

    private static Step toolDelta(Step step, JsonNode toolCall) {
        String id = toolCall.path("id").asString(null);
        Step opened = id == null ? step : openAfterClosing(step, toolUseBlock(id, toolCall.path("function").path("name").asString("")));
        String arguments = toolCall.path("function").path("arguments").asString("");
        if (arguments.isEmpty()) {
            return opened;
        }
        ObjectNode delta = NODES.objectNode().put("type", "input_json_delta").put("partial_json", arguments);
        return append(opened, blockDelta(opened.state().openIndex(), delta));
    }

    private static Step openAfterClosing(Step step, ObjectNode block) {
        Step closed = close(step.state());
        Step opened = open(closed.state(), block);
        return new Step(opened.state(), concat(step.events(), closed.events(), opened.events()));
    }

    private static ObjectNode toolUseBlock(String id, String name) {
        ObjectNode block = NODES.objectNode().put("type", "tool_use").put("id", id).put("name", name);
        block.putObject("input");
        return block;
    }

    private static Step open(State state, ObjectNode block) {
        ObjectNode start = typed("content_block_start").put("index", state.nextIndex());
        start.set("content_block", block);
        return new Step(state.withBlock(state.nextIndex() + 1, true), List.of(event(start)));
    }

    private static Step close(State state) {
        if (!state.blockOpen()) {
            return new Step(state, List.of());
        }
        ObjectNode stop = typed("content_block_stop").put("index", state.openIndex());
        return new Step(state.withBlock(state.nextIndex(), false), List.of(event(stop)));
    }

    private static Step finish(State state) {
        Step closed = close(state);
        ObjectNode messageDelta = typed("message_delta");
        messageDelta.set("delta", NODES.objectNode()
                .put("stop_reason", AnthropicResponseTranslation.stopReason(state.finishReason()))
                .putNull("stop_sequence"));
        messageDelta.set("usage", NODES.objectNode()
                .put("input_tokens", state.inputTokens())
                .put("output_tokens", state.outputTokens()));
        if (state.aether() != null) {
            messageDelta.set("aether", state.aether());
        }
        return new Step(closed.state(), concat(closed.events(), List.of(event(messageDelta), event(typed("message_stop")))));
    }

    private static Step failure(State state, JsonNode error) {
        ObjectNode detail = NODES.objectNode()
                .put("type", AnthropicResponseTranslation.errorType(error.path("code").asInt(500)))
                .put("message", error.path("message").asString(""));
        ObjectNode body = typed("error");
        body.set("error", detail);
        return new Step(state, List.of(event(body)));
    }

    private static AnthropicSseEvent blockDelta(int index, ObjectNode delta) {
        ObjectNode body = typed("content_block_delta").put("index", index);
        body.set("delta", delta);
        return event(body);
    }

    private static Step append(Step step, AnthropicSseEvent event) {
        return new Step(step.state(), concat(step.events(), List.of(event)));
    }

    private static ObjectNode typed(String type) {
        return NODES.objectNode().put("type", type);
    }

    private static AnthropicSseEvent event(ObjectNode data) {
        return new AnthropicSseEvent(data.get("type").asString(), data);
    }

    @SafeVarargs
    private static List<AnthropicSseEvent> concat(List<AnthropicSseEvent>... parts) {
        return Stream.of(parts).flatMap(List::stream).toList();
    }
}
