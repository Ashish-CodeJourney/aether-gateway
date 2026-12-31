package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.providers.GuardrailIntervention;
import com.aether.gateway.providers.ParameterSupport;
import com.aether.gateway.providers.anthropic.ClaudeParameters;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

final class ConverseTranslation {

    static final String RESPONSE_FORMAT_NOT_SUPPORTED = "response_format_not_supported";
    static final String TOOL_CHOICE_NOT_SUPPORTED = "tool_choice_not_supported";
    static final String UNSUPPORTED_PARAMETER = "unsupported_parameter";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** {@code inferenceConfig} has a token limit, stop sequences, a temperature up to 1 and top_p, for every model. */
    static final ParameterSupport PARAMETERS = ParameterSupport
            .ignoring(RequestParameter.TOP_K, RequestParameter.SEED, RequestParameter.FREQUENCY_PENALTY, RequestParameter.PRESENCE_PENALTY,
                    RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS)
            .withTemperatureAtMost(1)
            .alsoDroppingDefaults(ClaudeParameters::withoutDefaults)
            .alsoIgnoring(ClaudeParameters::ignoredByModel);

    private ConverseTranslation() {
    }

    /** The model provider's own filter. */
    static final String CONTENT_FILTERED = "content_filtered";
    private static final String GUARDRAIL_INTERVENED = "guardrail_intervened";

    record Refusal(String errorCode, String message) {
    }

    static JsonMapper json() {
        return JSON;
    }

    static Optional<Refusal> refusal(ChatCompletionRequest request) {
        return Stream.of(
                        refuseIf(!(request.responseFormat() instanceof ResponseFormat.Text), RESPONSE_FORMAT_NOT_SUPPORTED,
                                "response_format json_object/json_schema is not supported by the bedrock-converse provider type"),
                        refuseIf(request.thinking() != null, UNSUPPORTED_PARAMETER,
                                "thinking/reasoning_effort is not supported by the bedrock-converse provider type"),
                        refuseIf(isToolChoiceNone(request.toolChoice()), TOOL_CHOICE_NOT_SUPPORTED,
                                "tool_choice \"none\" is not supported by the bedrock-converse provider type; omit the tools instead"))
                .flatMap(Optional::stream)
                .findFirst();
    }

    private static Optional<Refusal> refuseIf(boolean condition, String errorCode, String message) {
        return condition ? Optional.of(new Refusal(errorCode, message)) : Optional.empty();
    }

    private static boolean isToolChoiceNone(String toolChoice) {
        return toolChoice != null && "none".equals(JSON.readTree(toolChoice).asString(null));
    }

    static byte[] requestBody(ChatCompletionRequest request) {
        ObjectNode body = JSON.createObjectNode();
        body.set("messages", messages(request.messages()));
        ArrayNode system = system(request.messages());
        if (!system.isEmpty()) {
            body.set("system", system);
        }
        ObjectNode inference = inferenceConfig(PARAMETERS.fit(request));
        if (!inference.isEmpty()) {
            body.set("inferenceConfig", inference);
        }
        if (!request.tools().isEmpty()) {
            body.set("toolConfig", toolConfig(request.tools(), request.toolChoice()));
        }
        return JSON.writeValueAsBytes(body);
    }

    private static ArrayNode system(List<ChatMessage> conversation) {
        ArrayNode system = JSON.createArrayNode();
        conversation.stream()
                .filter(message -> "system".equals(message.role()))
                .map(message -> text(message.content()))
                .forEach(system::add);
        return system;
    }

    private static ObjectNode inferenceConfig(ChatCompletionRequest request) {
        GenerationOptions options = request.options();
        ObjectNode config = JSON.createObjectNode();
        if (options.maxTokens() != null) {
            config.put("maxTokens", options.maxTokens());
        }
        if (request.temperature() != null) {
            config.put("temperature", request.temperature());
        }
        if (options.topP() != null) {
            config.put("topP", options.topP());
        }
        if (!options.stop().isEmpty()) {
            ArrayNode stops = config.putArray("stopSequences");
            options.stop().forEach(stops::add);
        }
        return config;
    }

    private static ObjectNode toolConfig(List<String> tools, String toolChoice) {
        ObjectNode config = JSON.createObjectNode();
        ArrayNode specs = config.putArray("tools");
        tools.stream().map(JSON::readTree).map(tool -> toolSpec(tool.path("function"))).forEach(specs::add);
        if (toolChoice != null) {
            config.set("toolChoice", toolChoice(JSON.readTree(toolChoice)));
        }
        return config;
    }

    private static ObjectNode toolSpec(JsonNode function) {
        ObjectNode spec = JSON.createObjectNode();
        ObjectNode inner = spec.putObject("toolSpec");
        inner.put("name", function.path("name").asString());
        if (function.hasNonNull("description")) {
            inner.put("description", function.get("description").asString());
        }
        inner.putObject("inputSchema").set("json", function.hasNonNull("parameters") ? function.get("parameters") : emptyObjectSchema());
        return spec;
    }

    private static ObjectNode emptyObjectSchema() {
        ObjectNode schema = JSON.createObjectNode().put("type", "object");
        schema.putObject("properties");
        return schema;
    }

    private static ObjectNode toolChoice(JsonNode choice) {
        ObjectNode translated = JSON.createObjectNode();
        String forcedName = choice.path("function").path("name").asString(null);
        if (forcedName != null) {
            translated.putObject("tool").put("name", forcedName);
            return translated;
        }
        translated.putObject("required".equals(choice.asString(null)) ? "any" : "auto");
        return translated;
    }

    private static ArrayNode messages(List<ChatMessage> conversation) {
        ArrayNode messages = JSON.createArrayNode();
        conversation.stream()
                .filter(message -> !"system".equals(message.role()))
                .forEach(message -> append(messages, message));
        return messages;
    }

    private static void append(ArrayNode messages, ChatMessage message) {
        if ("tool".equals(message.role())) {
            appendToolResult(messages, toolResult(message));
            return;
        }
        ObjectNode turn = messages.addObject().put("role", message.role());
        ArrayNode content = turn.putArray("content");
        message.attachments().forEach(attachment -> content.add(attachmentBlock(attachment)));
        if (!message.content().isEmpty() || (message.toolCalls().isEmpty() && message.attachments().isEmpty())) {
            content.add(text(message.content()));
        }
        message.toolCalls().forEach(call -> content.add(toolUse(call)));
    }

    /** Converse takes raw bytes (base64 in JSON) and a short format name; URLs are refused before this point. */
    private static ObjectNode attachmentBlock(Attachment attachment) {
        String format = attachment.mediaType().substring(attachment.mediaType().indexOf('/') + 1);
        ObjectNode block = JSON.createObjectNode();
        if (attachment.kind() == Attachment.Kind.IMAGE) {
            ObjectNode image = block.putObject("image").put("format", "jpg".equals(format) ? "jpeg" : format);
            image.putObject("source").put("bytes", attachment.data());
            return block;
        }
        ObjectNode document = block.putObject("document")
                .put("format", "plain".equals(format) ? "txt" : format)
                .put("name", "document");
        document.putObject("source").put("bytes", attachment.data());
        return block;
    }

    private static void appendToolResult(ArrayNode messages, ObjectNode result) {
        if (!messages.isEmpty() && isToolResultTurn(messages.get(messages.size() - 1))) {
            ((ArrayNode) messages.get(messages.size() - 1).get("content")).add(result);
            return;
        }
        messages.addObject().put("role", "user").putArray("content").add(result);
    }

    private static boolean isToolResultTurn(JsonNode turn) {
        return "user".equals(turn.path("role").asString(null))
                && StreamSupport.stream(turn.path("content").spliterator(), false).allMatch(block -> block.has("toolResult"));
    }

    private static ObjectNode text(String text) {
        return JSON.createObjectNode().put("text", text);
    }

    private static ObjectNode toolUse(ToolCall call) {
        ObjectNode block = JSON.createObjectNode();
        block.putObject("toolUse")
                .put("toolUseId", call.id())
                .put("name", call.functionName())
                .set("input", call.argumentsJson().isBlank() ? JSON.createObjectNode() : JSON.readTree(call.argumentsJson()));
        return block;
    }

    private static ObjectNode toolResult(ChatMessage message) {
        ObjectNode block = JSON.createObjectNode();
        ObjectNode result = block.putObject("toolResult").put("toolUseId", message.toolCallId());
        result.putArray("content").add(text(message.content()));
        return block;
    }

    static ChatCompletionResponse toDomainResponse(JsonNode response, String id, String model, long created) {
        List<JsonNode> blocks = StreamSupport.stream(response.at("/output/message/content").spliterator(), false).toList();
        String text = blocks.stream()
                .filter(block -> block.has("text"))
                .map(block -> block.get("text").asString())
                .collect(Collectors.joining());
        List<ToolCall> toolCalls = blocks.stream()
                .filter(block -> block.has("toolUse"))
                .map(block -> block.get("toolUse"))
                .map(use -> new ToolCall(use.path("toolUseId").asString(null), "function", use.path("name").asString(), use.path("input").toString()))
                .toList();
        var choice = new ChatCompletionChoice(0, new ChatMessage("assistant", text, toolCalls, null),
                finishReason(response.path("stopReason").asString(null), response));
        return new ChatCompletionResponse(id, "chat.completion", created, model, List.of(choice), usage(response.path("usage")));
    }

    /** {@code report} is the object with the usage and the trace: the answer itself, or a stream's {@code metadata}. */
    static void requireNotBlocked(String stopReason, JsonNode report) {
        boolean blocked = CONTENT_FILTERED.equals(stopReason)
                || GUARDRAIL_INTERVENED.equals(stopReason) && GuardrailIntervention.in(report.path("trace")) == GuardrailIntervention.BLOCKED;
        if (blocked) {
            throw blocked(stopReason, report);
        }
    }

    /** For an answer without a message: a guardrail that intervened then left nothing, whether or not a trace says so. */
    static void requireNotWithheld(JsonNode response) {
        if (GUARDRAIL_INTERVENED.equals(response.path("stopReason").asString(null))) {
            throw blocked(GUARDRAIL_INTERVENED, response);
        }
    }

    private static ProviderStreamException blocked(String stopReason, JsonNode report) {
        return UpstreamFailure.contentFiltered(Optional.of(stopReason)).withUsage(reportedUsage(report)).asStreamException();
    }

    static Optional<Usage> reportedUsage(JsonNode report) {
        return Optional.of(report.path("usage")).filter(usage -> !usage.isEmpty()).map(ConverseTranslation::usage);
    }

    static String finishReason(String stopReason, JsonNode report) {
        return GUARDRAIL_INTERVENED.equals(stopReason) && GuardrailIntervention.in(report.path("trace")) == GuardrailIntervention.MASKED
                ? "stop"
                : finishReason(stopReason);
    }

    private static String finishReason(String stopReason) {
        if (stopReason == null) {
            return null;
        }
        return switch (stopReason) {
            case "max_tokens", "model_context_window_exceeded" -> "length";
            case "tool_use" -> "tool_calls";
            case GUARDRAIL_INTERVENED, CONTENT_FILTERED -> "content_filter";
            default -> "stop";
        };
    }

    static Usage usage(JsonNode usage) {
        return Usage.withCache(
                usage.path("inputTokens").asInt(0),
                usage.path("outputTokens").asInt(0),
                usage.path("cacheWriteInputTokens").asInt(0),
                usage.path("cacheReadInputTokens").asInt(0));
    }
}
