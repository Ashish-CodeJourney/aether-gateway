package com.aether.gateway.proxy.web.responses;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

public final class ResponsesStreamTranslation {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String DONE = "[DONE]";

    private ResponsesStreamTranslation() {
    }

    public record Call(int index, String itemId, String callId, String name, String arguments, int outputIndex) {
        Call withArguments(String fragment) {
            return new Call(index, itemId, callId, name, arguments + fragment, outputIndex);
        }
    }

    public record State(
            String responseId, String model, long createdAt, int sequence,
            String messageItemId, int messageOutputIndex, String text,
            List<Call> calls, int nextOutputIndex, String finishReason, JsonNode usage, JsonNode aether) {

        State nextSequence() {
            return new State(responseId, model, createdAt, sequence + 1, messageItemId, messageOutputIndex, text, calls,
                    nextOutputIndex, finishReason, usage, aether);
        }

        State withText(String added) {
            return new State(responseId, model, createdAt, sequence, messageItemId, messageOutputIndex, text + added, calls,
                    nextOutputIndex, finishReason, usage, aether);
        }

        State withMessageOpened() {
            return new State(responseId, model, createdAt, sequence, "msg_" + responseId, nextOutputIndex, text, calls,
                    nextOutputIndex + 1, finishReason, usage, aether);
        }

        State withCalls(List<Call> replaced, int outputIndex) {
            return new State(responseId, model, createdAt, sequence, messageItemId, messageOutputIndex, text, replaced,
                    outputIndex, finishReason, usage, aether);
        }

        State withFinishReason(String reason) {
            return new State(responseId, model, createdAt, sequence, messageItemId, messageOutputIndex, text, calls,
                    nextOutputIndex, reason, usage, aether);
        }

        State withUsage(JsonNode latest) {
            return new State(responseId, model, createdAt, sequence, messageItemId, messageOutputIndex, text, calls,
                    nextOutputIndex, finishReason, latest, aether);
        }

        State withAether(JsonNode summary) {
            return new State(responseId, model, createdAt, sequence, messageItemId, messageOutputIndex, text, calls,
                    nextOutputIndex, finishReason, usage, summary);
        }

        Optional<Call> call(int index) {
            return calls.stream().filter(call -> call.index() == index).findFirst();
        }
    }

    public record Step(State state, List<JsonNode> events) {

        Step then(StepFunction next) {
            Step following = next.apply(state);
            return new Step(following.state(), Stream.concat(events.stream(), following.events().stream()).toList());
        }
    }

    @FunctionalInterface
    interface StepFunction {
        Step apply(State state);
    }

    public static Step start(String responseId, String model, long createdAt) {
        State initial = new State(responseId, model, createdAt, 0, null, -1, "", List.of(), 0, null, null, null);
        return new Step(initial, List.of())
                .then(state -> event(state, "response.created", node -> node.set("response", response(state, "in_progress"))))
                .then(state -> event(state, "response.in_progress", node -> node.set("response", response(state, "in_progress"))));
    }

    public static Step next(State state, String data) {
        if (DONE.equals(data)) {
            return finish(state);
        }
        JsonNode chunk = JSON.readTree(data);
        if (chunk.has("error")) {
            return event(state, "error", node -> node
                    .put("code", chunk.path("error").path("code").asString(""))
                    .put("message", chunk.path("error").path("message").asString("")));
        }
        State withUsage = chunk.hasNonNull("usage") ? state.withUsage(chunk.get("usage")) : state;
        State withAether = chunk.hasNonNull("aether") ? withUsage.withAether(chunk.get("aether")) : withUsage;
        JsonNode choice = chunk.path("choices").path(0);
        String finishReason = choice.path("finish_reason").asString(null);
        State withFinish = finishReason == null ? withAether : withAether.withFinishReason(finishReason);
        Step afterText = textDelta(withFinish, choice.path("delta").path("content").asString(""));
        return choice.path("delta").path("tool_calls").valueStream()
                .reduce(afterText, (step, toolCall) -> step.then(current -> toolCallDelta(current, toolCall)), (a, b) -> b);
    }

    private static Step textDelta(State state, String text) {
        if (text.isEmpty()) {
            return new Step(state, List.of());
        }
        Step opened = state.messageItemId() != null ? new Step(state, List.of()) : openMessage(state.withMessageOpened());
        return opened.then(current -> event(current.withText(text), "response.output_text.delta", node -> node
                .put("item_id", current.messageItemId())
                .put("output_index", current.messageOutputIndex())
                .put("content_index", 0)
                .put("delta", text)));
    }

    private static Step openMessage(State state) {
        return event(state, "response.output_item.added", node -> node
                .put("output_index", state.messageOutputIndex())
                .set("item", messageItem(state.messageItemId(), "in_progress", List.of())))
                .then(current -> event(current, "response.content_part.added", node -> node
                        .put("item_id", current.messageItemId())
                        .put("output_index", current.messageOutputIndex())
                        .put("content_index", 0)
                        .set("part", ResponsesResponseTranslation.outputText(""))));
    }

    private static Step toolCallDelta(State state, JsonNode toolCall) {
        int index = toolCall.path("index").asInt(0);
        String fragment = toolCall.path("function").path("arguments").asString("");
        Optional<Call> existing = state.call(index);
        if (existing.isEmpty()) {
            Call call = new Call(index, "fc_" + toolCall.path("id").asString(""), toolCall.path("id").asString(""),
                    toolCall.path("function").path("name").asString(""), "", state.nextOutputIndex());
            State withCall = state.withCalls(append(state.calls(), call), state.nextOutputIndex() + 1);
            Step added = event(withCall, "response.output_item.added", node -> node
                    .put("output_index", call.outputIndex())
                    .set("item", ResponsesResponseTranslation.functionCallItem(call.itemId(), call.callId(), call.name(), "", "in_progress")));
            return fragment.isEmpty() ? added : added.then(current -> argumentsDelta(current, call, fragment));
        }
        return fragment.isEmpty() ? new Step(state, List.of()) : argumentsDelta(state, existing.get(), fragment);
    }

    private static Step argumentsDelta(State state, Call call, String fragment) {
        List<Call> updated = state.calls().stream()
                .map(each -> each.index() == call.index() ? each.withArguments(fragment) : each)
                .toList();
        return event(state.withCalls(updated, state.nextOutputIndex()), "response.function_call_arguments.delta", node -> node
                .put("item_id", call.itemId())
                .put("output_index", call.outputIndex())
                .put("delta", fragment));
    }

    private static Step finish(State state) {
        Step closedMessage = state.messageItemId() == null ? new Step(state, List.of()) : closeMessage(state);
        Step closedCalls = state.calls().stream()
                .reduce(closedMessage, (step, call) -> step.then(current -> closeCall(current, call)), (a, b) -> b);
        boolean incomplete = "length".equals(state.finishReason());
        return closedCalls.then(current -> event(current, incomplete ? "response.incomplete" : "response.completed",
                node -> node.set("response", finalResponse(current, incomplete))));
    }

    private static Step closeMessage(State state) {
        return event(state, "response.output_text.done", node -> node
                .put("item_id", state.messageItemId())
                .put("output_index", state.messageOutputIndex())
                .put("content_index", 0)
                .put("text", state.text()))
                .then(current -> event(current, "response.content_part.done", node -> node
                        .put("item_id", current.messageItemId())
                        .put("output_index", current.messageOutputIndex())
                        .put("content_index", 0)
                        .set("part", ResponsesResponseTranslation.outputText(current.text()))))
                .then(current -> event(current, "response.output_item.done", node -> node
                        .put("output_index", current.messageOutputIndex())
                        .set("item", messageItem(current.messageItemId(), "completed",
                                List.of(ResponsesResponseTranslation.outputText(current.text()))))));
    }

    private static Step closeCall(State state, Call call) {
        Call finished = state.call(call.index()).orElse(call);
        return event(state, "response.function_call_arguments.done", node -> node
                .put("item_id", finished.itemId())
                .put("output_index", finished.outputIndex())
                .put("arguments", finished.arguments()))
                .then(current -> event(current, "response.output_item.done", node -> node
                        .put("output_index", finished.outputIndex())
                        .set("item", completedCall(finished))));
    }

    private static ObjectNode finalResponse(State state, boolean incomplete) {
        ObjectNode response = response(state, incomplete ? "incomplete" : "completed");
        if (incomplete) {
            response.putObject("incomplete_details").put("reason", "max_output_tokens");
        }
        ArrayNode output = response.putArray("output");
        if (state.messageItemId() != null) {
            output.add(messageItem(state.messageItemId(), "completed", List.of(ResponsesResponseTranslation.outputText(state.text()))));
        }
        state.calls().stream().map(ResponsesStreamTranslation::completedCall).forEach(output::add);
        response.put("output_text", state.text());
        response.set("usage", usage(state.usage()));
        if (state.aether() != null) {
            response.set("aether", state.aether());
        }
        return response;
    }

    private static ObjectNode completedCall(Call call) {
        return ResponsesResponseTranslation.functionCallItem(call.itemId(), call.callId(), call.name(), call.arguments(), "completed");
    }

    private static ObjectNode usage(JsonNode chatUsage) {
        ObjectNode node = JSON.createObjectNode()
                .put("input_tokens", chatUsage == null ? 0 : chatUsage.path("prompt_tokens").asInt(0))
                .put("output_tokens", chatUsage == null ? 0 : chatUsage.path("completion_tokens").asInt(0))
                .put("total_tokens", chatUsage == null ? 0 : chatUsage.path("total_tokens").asInt(0));
        node.putObject("input_tokens_details")
                .put("cached_tokens", chatUsage == null ? 0 : chatUsage.path("prompt_tokens_details").path("cached_tokens").asInt(0));
        node.putObject("output_tokens_details").put("reasoning_tokens", 0);
        return node;
    }

    private static ObjectNode response(State state, String status) {
        ObjectNode response = ResponsesResponseTranslation.envelope(state.responseId(), state.createdAt(), state.model(), status);
        response.putArray("output");
        return response;
    }

    private static ObjectNode messageItem(String id, String status, List<ObjectNode> content) {
        ObjectNode item = JSON.createObjectNode()
                .put("type", "message")
                .put("id", id)
                .put("status", status)
                .put("role", "assistant");
        ArrayNode parts = item.putArray("content");
        content.forEach(parts::add);
        return item;
    }

    private static Step event(State state, String type, java.util.function.Consumer<ObjectNode> fill) {
        ObjectNode node = JSON.createObjectNode().put("type", type).put("sequence_number", state.sequence());
        fill.accept(node);
        return new Step(state.nextSequence(), List.of(node));
    }

    private static List<Call> append(List<Call> calls, Call call) {
        return Stream.concat(calls.stream(), Stream.of(call)).toList();
    }
}
