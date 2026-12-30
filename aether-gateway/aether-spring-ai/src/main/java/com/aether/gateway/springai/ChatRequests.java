package com.aether.gateway.springai;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ToolCall;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.util.MimeType;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.Base64;
import java.util.List;
import java.util.stream.Stream;

/** Spring AI's prompt and options as Aether's provider-neutral request. */
final class ChatRequests {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private ChatRequests() {
    }

    static ChatCompletionRequest from(Prompt prompt, AetherChatOptions options, boolean stream) {
        return new ChatCompletionRequest(
                options.getModel(),
                prompt.getInstructions().stream().flatMap(ChatRequests::messages).toList(),
                stream,
                options.getTemperature(),
                toolDefinitions(options.getToolCallbacks()),
                options.getToolChoice() == null ? null : toolChoice(options.getToolChoice()),
                null,
                generationOptions(options),
                options.getResponseFormat());
    }

    private static GenerationOptions generationOptions(AetherChatOptions options) {
        return new GenerationOptions(options.getMaxTokens(), options.getStopSequences(), options.getTopP(), options.getTopK(), options.getSeed())
                .withFrequencyPenalty(options.getFrequencyPenalty())
                .withPresencePenalty(options.getPresencePenalty())
                .withLogitBias(options.getLogitBias())
                .withParallelToolCalls(options.getParallelToolCalls())
                .withStrict(Boolean.TRUE.equals(options.getStrictParameters()));
    }

    private static Stream<ChatMessage> messages(Message message) {
        return switch (message) {
            case ToolResponseMessage results -> results.getResponses().stream()
                    .map(result -> new ChatMessage("tool", textOrEmpty(result.responseData()), List.of(), result.id()));
            case AssistantMessage assistant -> Stream.of(assistantTurn(assistant));
            case UserMessage user -> Stream.of(new ChatMessage("user", textOrEmpty(user.getText()))
                    .withAttachments(user.getMedia().stream().map(ChatRequests::attachment).toList()));
            default -> Stream.of(new ChatMessage(message.getMessageType().getValue(), textOrEmpty(message.getText())));
        };
    }

    private static ChatMessage assistantTurn(AssistantMessage assistant) {
        if (!assistant.getMedia().isEmpty()) {
            throw new IllegalArgumentException(
                    "Aether's provider-neutral request carries attachments on user messages only; remove the media from the assistant message");
        }
        ChatMessage built = new ChatMessage("assistant", textOrEmpty(assistant.getText()),
                assistant.getToolCalls().stream().map(ChatRequests::toolCall).toList(), null);
        return GatewayAnswer.ownOrBuilt(assistant, built);
    }

    private static ToolCall toolCall(AssistantMessage.ToolCall call) {
        return new ToolCall(call.id(), call.type(), call.name(), call.arguments());
    }

    private static Attachment attachment(Media media) {
        Attachment.Kind kind = kindOf(media.getMimeType());
        return switch (media.getData()) {
            case byte[] bytes -> Attachment.inline(kind, mediaType(media.getMimeType()), Base64.getEncoder().encodeToString(bytes));
            case String url -> Attachment.fromUrl(kind, url);
            default -> throw new IllegalArgumentException(
                    "Media must be bytes or a URL to be sent through Aether, not " + media.getData().getClass().getName());
        };
    }

    private static Attachment.Kind kindOf(MimeType type) {
        if ("image".equals(type.getType())) {
            return Attachment.Kind.IMAGE;
        }
        if ("application".equals(type.getType()) && "pdf".equals(type.getSubtype())) {
            return Attachment.Kind.DOCUMENT;
        }
        throw new IllegalArgumentException(
                "Aether's provider-neutral request carries images and PDF documents, not " + mediaType(type) + "; remove the media");
    }

    private static String mediaType(MimeType type) {
        return type.getType() + "/" + type.getSubtype();
    }

    private static List<String> toolDefinitions(List<ToolCallback> callbacks) {
        return callbacks == null ? List.of() : callbacks.stream().map(ToolCallback::getToolDefinition).map(ChatRequests::toolDefinition).toList();
    }

    private static String toolDefinition(ToolDefinition definition) {
        ObjectNode function = JSON.createObjectNode().put("name", definition.name()).put("description", definition.description());
        function.set("parameters", JSON.readTree(definition.inputSchema()));
        ObjectNode tool = JSON.createObjectNode().put("type", "function");
        tool.set("function", function);
        return tool.toString();
    }

    private static String toolChoice(AetherToolChoice choice) {
        if (choice.mode() != AetherToolChoice.Mode.FUNCTION) {
            return JSON.writeValueAsString(choice.mode().name().toLowerCase(java.util.Locale.ROOT));
        }
        ObjectNode chosen = JSON.createObjectNode().put("type", "function");
        chosen.set("function", JSON.createObjectNode().put("name", choice.functionName()));
        return chosen.toString();
    }

    private static String textOrEmpty(String text) {
        return text == null ? "" : text;
    }
}
