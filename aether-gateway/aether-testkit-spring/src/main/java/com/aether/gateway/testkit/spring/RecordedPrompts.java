package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ToolCall;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/** A Spring AI prompt as the request a cassette keeps: what every provider has in common. */
final class RecordedPrompts {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String UNNAMED_MODEL = "unspecified";

    private RecordedPrompts() {
    }

    /** The prompt's own options, or the model's where the prompt has none, as the model itself chooses between them. */
    static ChatCompletionRequest request(Prompt prompt, ChatOptions ofTheModel, boolean stream) {
        ChatOptions options = optionsOf(prompt, ofTheModel);
        String model = options.getModel() == null || options.getModel().isBlank() ? ofTheModel.getModel() : options.getModel();
        return new ChatCompletionRequest(
                model == null || model.isBlank() ? UNNAMED_MODEL : model,
                prompt.getInstructions().stream().flatMap(RecordedPrompts::messages).toList(),
                stream,
                options.getTemperature(),
                options instanceof ToolCallingChatOptions tools ? toolDefinitions(tools.getToolCallbacks()) : List.of(),
                null,
                null,
                GenerationOptions.NONE.withStop(options.getStopSequences()),
                options instanceof StructuredOutputChatOptions structured ? responseFormat(structured.getOutputSchema()) : ResponseFormat.TEXT);
    }

    /**
     * The numbers the model is asked with, as they are: a model may take
     * values the gateway refuses, such as -1 for no token limit.
     */
    static Map<String, Number> options(Prompt prompt, ChatOptions ofTheModel) {
        ChatOptions options = optionsOf(prompt, ofTheModel);
        Map<String, Number> given = new LinkedHashMap<>();
        given.put("maxTokens", options.getMaxTokens());
        given.put("topP", options.getTopP());
        given.put("topK", options.getTopK());
        given.put("frequencyPenalty", options.getFrequencyPenalty());
        given.put("presencePenalty", options.getPresencePenalty());
        given.values().removeIf(Objects::isNull);
        return given;
    }

    private static ChatOptions optionsOf(Prompt prompt, ChatOptions ofTheModel) {
        return prompt.getOptions() == null ? ofTheModel : prompt.getOptions();
    }

    private static ResponseFormat responseFormat(String schema) {
        return schema == null || schema.isBlank() ? ResponseFormat.TEXT : new ResponseFormat.JsonSchema(null, schema, true);
    }

    private static Stream<ChatMessage> messages(Message message) {
        return switch (message) {
            case ToolResponseMessage results -> results.getResponses().stream()
                    .map(result -> new ChatMessage("tool", textOrEmpty(result.responseData()), List.of(), toolCallId(result)));
            case AssistantMessage assistant -> Stream.of(new ChatMessage("assistant", textOrEmpty(assistant.getText()),
                    assistant.getToolCalls().stream().map(RecordedPrompts::toolCall).toList(), null).withAttachments(attachments(assistant.getMedia())));
            case UserMessage user -> Stream.of(new ChatMessage("user", textOrEmpty(user.getText())).withAttachments(attachments(user.getMedia())));
            default -> Stream.of(new ChatMessage(message.getMessageType().getValue(), textOrEmpty(message.getText())));
        };
    }

    /** A provider without call ids is matched to its call by the tool's name. */
    private static String toolCallId(ToolResponseMessage.ToolResponse result) {
        return result.id() == null || result.id().isBlank() ? result.name() : result.id();
    }

    private static ToolCall toolCall(AssistantMessage.ToolCall call) {
        return new ToolCall(call.id(), call.type(), call.name(), call.arguments());
    }

    private static List<Attachment> attachments(List<Media> media) {
        return media.stream().map(RecordedPrompts::attachment).toList();
    }

    private static Attachment attachment(Media media) {
        Attachment.Kind kind = "image".equals(media.getMimeType().getType()) ? Attachment.Kind.IMAGE : Attachment.Kind.DOCUMENT;
        return media.getData() instanceof byte[] bytes
                ? Attachment.inline(kind, media.getMimeType().getType() + "/" + media.getMimeType().getSubtype(), Base64.getEncoder().encodeToString(bytes))
                : Attachment.fromUrl(kind, String.valueOf(media.getData()));
    }

    private static List<String> toolDefinitions(List<ToolCallback> callbacks) {
        return callbacks == null ? List.of() : callbacks.stream().map(ToolCallback::getToolDefinition).map(RecordedPrompts::toolDefinition).toList();
    }

    private static String toolDefinition(ToolDefinition definition) {
        ObjectNode function = JSON.createObjectNode().put("name", definition.name()).put("description", definition.description());
        function.set("parameters", JSON.readTree(definition.inputSchema()));
        ObjectNode tool = JSON.createObjectNode().put("type", "function");
        tool.set("function", function);
        return tool.toString();
    }

    private static String textOrEmpty(String text) {
        return text == null ? "" : text;
    }
}
