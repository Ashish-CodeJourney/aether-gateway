package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The only place HTTP-facing DTOs and gateway-core domain types cross,
 * keeping the controller thin per the hexagonal boundary check
 * (see docs/design/module-boundaries.md).
 */
@Component
public class ChatCompletionDtoMapper {

    private static final String CACHED_IGNORED_PARAMETERS = "aether_ignored_parameters";

    // Only needed for SSE data payloads, which the controller must hand
    // Spring a pre-serialised String for; every other response uses
    // Spring's own globally snake_case-configured ObjectMapper directly.
    private final ObjectMapper sseJsonMapper = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .build();

    public ChatCompletionRequest toDomain(ChatCompletionRequestDto dto) {
        List<ChatMessage> messages = present(dto.messages(), "messages").stream()
                .map(this::toDomainMessage)
                .toList();
        boolean stream = dto.stream() != null && dto.stream();
        List<String> tools = dto.tools() == null ? List.of() : dto.tools().stream()
                .map(JsonNode::toString)
                .toList();
        String toolChoice = dto.toolChoice() == null || dto.toolChoice().isNull() ? null : dto.toolChoice().toString();
        return new ChatCompletionRequest(dto.model(), messages, stream, dto.temperature(), tools, toolChoice, thinking(dto), options(dto), responseFormat(dto.responseFormat()));
    }

    /** JSON can say null where the API has an object. */
    private static <T> List<T> present(List<T> values, String field) {
        if (values == null) {
            throw new IllegalArgumentException(field + " must be an array");
        }
        IntStream.range(0, values.size()).filter(index -> values.get(index) == null).findFirst().ifPresent(index -> {
            throw new IllegalArgumentException(field + "[" + index + "] must not be null");
        });
        return values;
    }

    private static ResponseFormat responseFormat(JsonNode format) {
        if (format == null || format.isNull()) {
            return ResponseFormat.TEXT;
        }
        String type = format.path("type").asString("text");
        return switch (type) {
            case "text" -> ResponseFormat.TEXT;
            case "json_object" -> new ResponseFormat.JsonObject();
            case "json_schema" -> new ResponseFormat.JsonSchema(
                    format.path("json_schema").path("name").asString(null),
                    format.path("json_schema").path("schema").isMissingNode() ? null : format.path("json_schema").path("schema").toString(),
                    format.path("json_schema").path("strict").asBoolean(false));
            default -> throw new IllegalArgumentException("response_format.type must be text, json_object or json_schema (got " + type + ")");
        };
    }

    private static GenerationOptions options(ChatCompletionRequestDto dto) {
        Integer maxTokens = dto.maxCompletionTokens() != null ? dto.maxCompletionTokens() : dto.maxTokens();
        return new GenerationOptions(maxTokens, stopSequences(dto.stop()), dto.topP(), dto.topK(), dto.seed())
                .withFrequencyPenalty(dto.frequencyPenalty())
                .withPresencePenalty(dto.presencePenalty())
                .withLogitBias(logitBias(dto.logitBias()))
                .withParallelToolCalls(dto.parallelToolCalls());
    }

    private static Map<String, Integer> logitBias(JsonNode bias) {
        if (bias == null || bias.isNull()) {
            return Map.of();
        }
        if (!bias.isObject() || !bias.valueStream().allMatch(ChatCompletionDtoMapper::isWholeNumber)) {
            throw new IllegalArgumentException("logit_bias must be an object of token ids and integers between -100 and 100");
        }
        return bias.propertyStream().collect(Collectors.toMap(Map.Entry::getKey, token -> (int) token.getValue().asDouble()));
    }

    /** {@code -100.0} is the number {@code -100}. */
    private static boolean isWholeNumber(JsonNode value) {
        double number = value.isNumber() ? value.asDouble(Double.NaN) : Double.NaN;
        return number == Math.rint(number) && Math.abs(number) <= Integer.MAX_VALUE;
    }

    private static List<String> stopSequences(JsonNode stop) {
        if (stop == null || stop.isNull()) {
            return List.of();
        }
        if (stop.isString()) {
            return List.of(stop.asString());
        }
        if (!stop.isArray() || stop.valueStream().anyMatch(JsonNode::isContainer)) {
            throw new IllegalArgumentException("stop must be a string or an array of strings");
        }
        return stop.valueStream().map(JsonNode::asString).toList();
    }

    private static ThinkingConfig thinking(ChatCompletionRequestDto dto) {
        if (dto.thinking() != null && "enabled".equals(dto.thinking().path("type").asString(null))) {
            return new ThinkingConfig(dto.thinking().path("budget_tokens").asInt(0));
        }
        return ThinkingConfig.fromReasoningEffort(dto.reasoningEffort()).orElse(null);
    }

    private static CacheControl toDomain(CacheControlDto dto) {
        return dto == null ? null : new CacheControl(dto.type(), dto.ttl());
    }

    private static ThinkingBlock toDomain(ThinkingBlockDto dto) {
        return new ThinkingBlock(dto.type(), dto.thinking(), dto.signature(), dto.data());
    }

    private static ThinkingBlockDto toDto(ThinkingBlock block) {
        return new ThinkingBlockDto(block.type(), block.thinking(), block.signature(), block.data());
    }

    private ChatMessage toDomainMessage(ChatMessageDto dto) {
        List<ToolCall> toolCalls = dto.toolCalls() == null ? List.of() : present(dto.toolCalls(), "messages.tool_calls").stream()
                .map(call -> new ToolCall(
                        call.id(),
                        call.type(),
                        call.function() == null ? null : call.function().name(),
                        call.function() == null ? null : call.function().arguments()))
                .toList();
        // OpenAI sends "content": null on an assistant turn that only calls tools.
        String content = dto.content() == null && !toolCalls.isEmpty() ? "" : dto.content();
        List<ThinkingBlock> thinkingBlocks = dto.thinkingBlocks() == null ? List.of() : present(dto.thinkingBlocks(), "messages.thinking_blocks").stream()
                .map(ChatCompletionDtoMapper::toDomain)
                .toList();
        return new ChatMessage(dto.role(), content, toolCalls, dto.toolCallId(), toDomain(dto.cacheControl()), thinkingBlocks,
                dto.attachments());
    }

    public ChatCompletionResponseDto toDto(ChatCompletionResponse response) {
        List<ChoiceDto> choices = response.choices().stream()
                .map(this::toChoiceDto)
                .toList();
        var usage = toDto(response.usage());
        return new ChatCompletionResponseDto(
                response.id(), response.object(), response.created(), response.model(), choices, usage);
    }

    static UsageDto toDto(Usage usage) {
        if (usage.cacheWriteTokens() == 0 && usage.cacheReadTokens() == 0) {
            return new UsageDto(usage.promptTokens(), usage.completionTokens(), usage.totalTokens());
        }
        return new UsageDto(
                usage.promptTokens(), usage.completionTokens(), usage.totalTokens(),
                new UsageDto.PromptTokensDetailsDto(usage.cacheReadTokens()), usage.cacheWriteTokens(), usage.cacheReadTokens());
    }

    private ChoiceDto toChoiceDto(ChatCompletionChoice choice) {
        ChatMessage message = choice.message();
        List<ToolCallDto> toolCalls = message.toolCalls().stream()
                .map(call -> new ToolCallDto(null, call.id(), call.type(), new FunctionCallDto(call.functionName(), call.argumentsJson())))
                .toList();
        String content = message.content().isEmpty() && !toolCalls.isEmpty() ? null : message.content();
        var messageDto = new ChatMessageDto(
                message.role(), content, toolCalls, message.toolCallId(), null,
                message.thinkingBlocks().isEmpty() ? null : message.reasoningContent(),
                message.thinkingBlocks().isEmpty() ? null : message.thinkingBlocks().stream().map(ChatCompletionDtoMapper::toDto).toList());
        return new ChoiceDto(choice.index(), messageDto, choice.finishReason());
    }

    public StreamChunkResponseDto toDto(ProviderResponse.StreamChunk chunk, String model) {
        List<ToolCallDto> toolCalls = chunk.toolCallDeltas().stream()
                .map(this::toToolCallFragment)
                .toList();
        String content = chunk.deltaContent().isEmpty() && (!toolCalls.isEmpty() || chunk.thinkingDelta() != null) ? null : chunk.deltaContent();
        var delta = new DeltaDto(content, toolCalls, reasoningDelta(chunk.thinkingDelta()), thinkingBlockDelta(chunk.thinkingDelta()));
        String finishReason = chunk.last() ? (chunk.finishReason() != null ? chunk.finishReason() : "stop") : null;
        var choice = new StreamChoiceDto(0, delta, finishReason);
        return new StreamChunkResponseDto(
                chunk.id(), "chat.completion.chunk", Instant.now().getEpochSecond(), model, List.of(choice),
                chunk.usage() == null ? null : toDto(chunk.usage()));
    }

    private static String reasoningDelta(ThinkingBlock delta) {
        return delta == null || delta.isRedacted() ? null : delta.thinking();
    }

    private static List<ThinkingBlockDto> thinkingBlockDelta(ThinkingBlock delta) {
        if (delta == null || (!delta.isRedacted() && delta.signature() == null)) {
            return null;
        }
        return List.of(toDto(new ThinkingBlock(delta.type(), null, delta.signature(), delta.data())));
    }

    private ToolCallDto toToolCallFragment(ToolCallDelta delta) {
        boolean introducesTheCall = delta.id() != null || delta.functionName() != null;
        return new ToolCallDto(
                delta.index(),
                delta.id(),
                introducesTheCall ? "function" : null,
                new FunctionCallDto(delta.functionName(), delta.argumentsFragment()));
    }

    public String toJson(Object value) {
        return sseJsonMapper.writeValueAsString(value);
    }

    /** Issue #108: reads back a stream chunk this mapper wrote, to add the receipt to the final {@code aether} chunk. */
    public StreamChunkResponseDto streamChunkFromJson(String json) {
        return sseJsonMapper.readValue(json, StreamChunkResponseDto.class);
    }

    /** The body kept in the cache: the response, and what its provider ignored, so that a later hit can still say so. */
    public String toCachedJson(ChatCompletionResponseDto response, Collection<RequestParameter> ignored) {
        if (ignored.isEmpty()) {
            return toJson(response);
        }
        ObjectNode body = sseJsonMapper.valueToTree(response);
        RequestParameter.wireNames(Set.copyOf(ignored)).forEach(body.putArray(CACHED_IGNORED_PARAMETERS)::add);
        return body.toString();
    }

    public Set<RequestParameter> ignoredParametersFromJson(String cachedJson) {
        if (!cachedJson.contains(CACHED_IGNORED_PARAMETERS)) {
            return Set.of();
        }
        return sseJsonMapper.readTree(cachedJson).path(CACHED_IGNORED_PARAMETERS).valueStream()
                .flatMap(name -> RequestParameter.named(name.asString("")).stream())
                .collect(Collectors.toUnmodifiableSet());
    }

    /** F4.1/F4.2: reconstructs a stored cache hit's body back into the response DTO, for a hit to look identical to a fresh response. */
    public ChatCompletionResponseDto responseFromJson(String json) {
        return sseJsonMapper.readValue(json, ChatCompletionResponseDto.class);
    }
}
