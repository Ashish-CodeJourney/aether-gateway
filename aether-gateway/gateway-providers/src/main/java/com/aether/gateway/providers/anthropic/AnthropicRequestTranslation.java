package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicMessage;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicRequestBlock;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicTool;
import com.aether.gateway.providers.anthropic.wire.WireCacheControl;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * OpenAI-format conversation and tool payloads to Anthropic's Messages
 * API shape:
 *
 * <ul>
 *   <li>a tool definition's {@code function.parameters} becomes
 *       {@code input_schema} (required by Anthropic, so an absent one
 *       becomes an empty object schema);</li>
 *   <li>{@code tool_choice} "auto"/"required"/"none"/a named function map
 *       to {@code auto}/{@code any}/{@code none}/{@code tool};</li>
 *   <li>an assistant turn's {@code tool_calls} become {@code tool_use}
 *       blocks, with the arguments string parsed back into the JSON
 *       object Anthropic expects as {@code input};</li>
 *   <li>{@code role: "tool"} turns become {@code tool_result} blocks in a
 *       user turn, with consecutive results merged into one turn: the API
 *       requires every result for an assistant turn's calls to arrive
 *       together in the very next user message;</li>
 *   <li>attachments become {@code image}/{@code document} blocks placed
 *       ahead of the turn's text, as Anthropic recommends.</li>
 * </ul>
 */
final class AnthropicRequestTranslation {

    private static final JsonMapper RAW_JSON = JsonMapper.builder().build();

    private AnthropicRequestTranslation() {
    }

    static List<WireAnthropicTool> tools(List<String> openAiTools) {
        if (openAiTools.isEmpty()) {
            return null;
        }
        return openAiTools.stream()
                .map(RAW_JSON::readTree)
                .map(tool -> toWireTool(tool, tool.path("function")))
                .toList();
    }

    private static WireAnthropicTool toWireTool(JsonNode tool, JsonNode function) {
        return new WireAnthropicTool(
                        function.path("name").asString(),
                        function.hasNonNull("description") ? function.get("description").asString() : null,
                        function.hasNonNull("parameters") ? function.get("parameters") : emptyObjectSchema(),
                        tool.hasNonNull("cache_control") ? tool.get("cache_control") : null);
    }

    private static JsonNode emptyObjectSchema() {
        ObjectNode schema = RAW_JSON.createObjectNode();
        schema.put("type", "object");
        schema.putObject("properties");
        return schema;
    }

    /**
     * {@code parallel_tool_calls} is, the other way round, a flag on Claude's
     * {@code tool_choice}, so it needs one: {@code auto} is what no
     * {@code tool_choice} means when there are tools.
     */
    static JsonNode toolChoice(ChatCompletionRequest request) {
        JsonNode choice = toolChoice(request.toolChoice());
        Boolean parallel = request.options().parallelToolCalls();
        if (parallel == null || request.tools().isEmpty()) {
            return choice;
        }
        ObjectNode flagged = choice == null ? RAW_JSON.createObjectNode().put("type", "auto") : (ObjectNode) choice;
        return "none".equals(flagged.path("type").asString(null)) ? flagged : flagged.put("disable_parallel_tool_use", !parallel);
    }

    private static JsonNode toolChoice(String openAiToolChoice) {
        if (openAiToolChoice == null) {
            return null;
        }
        JsonNode choice = RAW_JSON.readTree(openAiToolChoice);
        ObjectNode translated = RAW_JSON.createObjectNode();
        if (choice.isString()) {
            String type = switch (choice.asString()) {
                case "required" -> "any";
                case "none" -> "none";
                default -> "auto";
            };
            return translated.put("type", type);
        }
        String forcedName = choice.path("function").path("name").asString(null);
        if (forcedName == null) {
            return translated.put("type", "auto");
        }
        return translated.put("type", "tool").put("name", forcedName);
    }

    static List<WireAnthropicMessage> messages(List<ChatMessage> conversation) {
        List<WireAnthropicMessage> translated = new ArrayList<>();
        for (ChatMessage message : conversation) {
            if ("system".equals(message.role())) {
                continue;
            }
            if ("tool".equals(message.role())) {
                appendToolResult(translated, WireAnthropicRequestBlock.toolResult(message.toolCallId(), message.content())
                        .withCacheControl(WireCacheControl.from(message.cacheControl())));
                continue;
            }
            translated.add(markLastBlock(toWireMessage(message), WireCacheControl.from(message.cacheControl())));
        }
        return List.copyOf(translated);
    }

    private static void appendToolResult(List<WireAnthropicMessage> translated, WireAnthropicRequestBlock result) {
        if (!translated.isEmpty() && isToolResultTurn(translated.getLast())) {
            var previous = translated.removeLast();
            var blocks = Stream.concat(blocksOf(previous).stream(), Stream.of(result)).toList();
            translated.add(new WireAnthropicMessage("user", blocks));
            return;
        }
        translated.add(new WireAnthropicMessage("user", List.of(result)));
    }

    private static boolean isToolResultTurn(WireAnthropicMessage message) {
        return "user".equals(message.role())
                && message.content() instanceof List<?> blocks
                && blocks.stream().allMatch(block -> block instanceof WireAnthropicRequestBlock b && "tool_result".equals(b.type()));
    }

    private static List<WireAnthropicRequestBlock> blocksOf(WireAnthropicMessage message) {
        return ((List<?>) message.content()).stream()
                .map(WireAnthropicRequestBlock.class::cast)
                .toList();
    }

    static Object system(List<ChatMessage> conversation, int autoCacheMinChars) {
        List<ChatMessage> systemMessages = conversation.stream().filter(m -> "system".equals(m.role())).toList();
        String text = systemMessages.stream().map(ChatMessage::content).collect(Collectors.joining("\n"));
        if (text.isBlank()) {
            return null;
        }
        WireCacheControl marker = systemMessages.stream()
                .map(ChatMessage::cacheControl)
                .filter(Objects::nonNull)
                .reduce((first, second) -> second)
                .map(WireCacheControl::from)
                .orElse(autoCacheMinChars > 0 && text.length() >= autoCacheMinChars ? WireCacheControl.from(CacheControl.EPHEMERAL) : null);
        if (marker == null) {
            return text;
        }
        return List.of(WireAnthropicRequestBlock.text(text).withCacheControl(marker));
    }

    private static WireAnthropicMessage markLastBlock(WireAnthropicMessage message, WireCacheControl marker) {
        if (marker == null) {
            return message;
        }
        List<WireAnthropicRequestBlock> blocks = message.content() instanceof String text
                ? List.of(WireAnthropicRequestBlock.text(text))
                : blocksOf(message);
        List<WireAnthropicRequestBlock> marked = Stream.concat(
                blocks.stream().limit(blocks.size() - 1L),
                Stream.of(blocks.getLast().withCacheControl(marker))).toList();
        return new WireAnthropicMessage(message.role(), marked);
    }

    private static WireAnthropicMessage toWireMessage(ChatMessage message) {
        List<ThinkingBlock> replayable = message.thinkingBlocks().stream()
                .filter(block -> block.isRedacted() || block.signature() != null)
                .toList();
        if (message.toolCalls().isEmpty() && replayable.isEmpty() && message.attachments().isEmpty()) {
            return new WireAnthropicMessage(message.role(), message.content());
        }
        Stream<WireAnthropicRequestBlock> attachments = message.attachments().stream()
                .map(WireAnthropicRequestBlock::attachment);
        Stream<WireAnthropicRequestBlock> thinking = replayable.stream()
                .map(WireAnthropicRequestBlock::thinking);
        Stream<WireAnthropicRequestBlock> text = message.content().isEmpty()
                ? Stream.empty()
                : Stream.of(WireAnthropicRequestBlock.text(message.content()));
        Stream<WireAnthropicRequestBlock> toolUses = message.toolCalls().stream()
                .map(AnthropicRequestTranslation::toToolUse);
        return new WireAnthropicMessage(message.role(), Stream.of(thinking, attachments, text, toolUses).flatMap(blocks -> blocks).toList());
    }

    private static WireAnthropicRequestBlock toToolUse(ToolCall call) {
        JsonNode input = call.argumentsJson().isBlank() ? RAW_JSON.createObjectNode() : RAW_JSON.readTree(call.argumentsJson());
        return WireAnthropicRequestBlock.toolUse(call.id(), call.functionName(), input);
    }
}
