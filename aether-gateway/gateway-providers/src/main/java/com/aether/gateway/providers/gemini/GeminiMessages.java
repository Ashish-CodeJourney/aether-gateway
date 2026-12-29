package com.aether.gateway.providers.gemini;

import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.providers.ReportedErrors;
import com.aether.gateway.providers.UpstreamFailures;
import com.aether.gateway.providers.gemini.wire.WireGeminiCandidate;
import com.aether.gateway.providers.gemini.wire.WireGeminiFunctionCall;
import com.aether.gateway.providers.gemini.wire.WireGeminiGenerationConfig;
import com.aether.gateway.providers.gemini.wire.WireGeminiPart;
import com.aether.gateway.providers.gemini.wire.WireGeminiPromptFeedback;
import com.aether.gateway.providers.gemini.wire.WireGeminiRequest;
import com.aether.gateway.providers.gemini.wire.WireGeminiResponse;
import com.aether.gateway.providers.gemini.wire.WireGeminiSystemInstruction;
import com.aether.gateway.providers.gemini.wire.WireGeminiThinkingConfig;
import com.aether.gateway.providers.ParameterSupport;
import com.aether.gateway.providers.gemini.wire.WireGeminiUsageMetadata;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

public final class GeminiMessages {

    public static final String INVALID_REQUEST = "invalid_request";

    private static final Set<String> BLOCKED = Set.of("SAFETY", "RECITATION", "BLOCKLIST", "PROHIBITED_CONTENT", "SPII",
            "IMAGE_SAFETY", "IMAGE_PROHIBITED_CONTENT", "IMAGE_RECITATION", "MODEL_ARMOR");

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    private GeminiMessages() {
    }

    /** Reads {@code totalTokens} from a Gemini or Vertex countTokens response. */
    public static java.util.OptionalInt totalTokens(tools.jackson.databind.JsonNode response) {
        return response != null && response.path("totalTokens").isInt()
                ? java.util.OptionalInt.of(response.get("totalTokens").asInt())
                : java.util.OptionalInt.empty();
    }

    public static JsonMapper mapper() {
        return MAPPER;
    }

    /** @deprecated every provider follows {@link FailureClassifier#isRetryable(int)}; kept for callers of the old per-provider rule. */
    @Deprecated
    public static boolean isRetryable(int status) {
        return FailureClassifier.isRetryable(status);
    }

    public static WireGeminiRequest toWireRequest(ChatCompletionRequest request) {
        return toWireRequest(request, GeminiParameters.GEMINI_API);
    }

    public static WireGeminiRequest toWireRequest(ChatCompletionRequest request, ParameterSupport parameters) {
        try {
            return new WireGeminiRequest(
                    GeminiRequestTranslation.contents(request.messages()),
                    systemInstruction(request.messages()),
                    GeminiRequestTranslation.tools(request.tools()),
                    GeminiRequestTranslation.toolConfig(request.toolChoice()),
                    generationConfig(parameters.fit(request)));
        } catch (GeminiRequestTranslation.UnknownToolCallIdException e) {
            throw new ProviderStreamException(400, INVALID_REQUEST, e.getMessage(), false);
        }
    }

    /** The completion in a 200's body, unless the body says that Gemini failed or blocked the prompt or the answer. */
    public static ProviderResponse.Completion completion(String providerName, String model, WireGeminiResponse wire) {
        requireAnAnswer(UpstreamFailures.requireBody(wire), wire.usageMetadata());
        if (!hasCandidates(wire)) {
            throw UpstreamFailures.unusable("The provider's response has no candidates");
        }
        return UpstreamFailures.completion(toDomainResponse(providerName, model, wire));
    }

    private static boolean hasCandidates(WireGeminiResponse wire) {
        return wire.candidates() != null && !wire.candidates().isEmpty();
    }

    private static void requireAnAnswer(WireGeminiResponse wire, WireGeminiUsageMetadata usage) {
        ReportedErrors.requireNone(wire.error());
        blockReason(wire).ifPresent(reason -> {
            throw UpstreamFailure.contentFiltered(Optional.of(reason))
                    .withUsage(Optional.ofNullable(usage).map(GeminiMessages::toUsage)).asStreamException();
        });
    }

    private static Optional<String> blockReason(WireGeminiResponse wire) {
        Optional<String> prompt = Optional.ofNullable(wire.promptFeedback()).map(WireGeminiPromptFeedback::blockReason);
        return prompt.or(() -> hasCandidates(wire)
                ? Optional.ofNullable(wire.candidates().get(0).finishReason()).filter(BLOCKED::contains)
                : Optional.empty());
    }

    public static ChatCompletionResponse toDomainResponse(String providerName, String model, WireGeminiResponse wire) {
        var candidate = wire.candidates().get(0);
        List<WireGeminiPart> parts = partsOf(candidate);
        List<WireGeminiFunctionCall> functionCalls = parts.stream()
                .map(WireGeminiPart::functionCall)
                .filter(Objects::nonNull)
                .toList();
        List<ToolCall> toolCalls = IntStream.range(0, functionCalls.size())
                .mapToObj(i -> toToolCall(i, functionCalls.get(i)))
                .toList();
        String finishReason = toolCalls.isEmpty() ? mapFinishReason(candidate.finishReason()) : "tool_calls";
        var choice = new ChatCompletionChoice(
                candidate.index(),
                new ChatMessage("assistant", replyText(parts), toolCalls, null, null, thoughtText(parts)
                        .map(text -> List.of(ThinkingBlock.thinking(text, null))).orElse(List.<ThinkingBlock>of())),
                finishReason);
        Usage usage = wire.usageMetadata() == null ? Usage.of(0, 0) : toUsage(wire.usageMetadata());
        return new ChatCompletionResponse(
                providerName + "-" + System.nanoTime(), "chat.completion", System.currentTimeMillis() / 1000,
                model, List.of(choice), usage);
    }

    /**
     * The last chunk is the one with both the finish reason and the usage.
     * Gemini sends them together. Should the finish reason come without,
     * its chunk is held back until the usage arrives or the stream ends,
     * and is not the last one after all if more of the answer follows.
     */
    public static Flux<ProviderResponse.StreamChunk> chunks(Flux<WireGeminiResponse> responses, String responseId) {
        return Flux.defer(() -> {
            AtomicInteger index = new AtomicInteger(0);
            AtomicInteger toolCallOrdinal = new AtomicInteger(0);
            AtomicReference<WireGeminiUsageMetadata> latestUsage = new AtomicReference<>();
            AtomicReference<ProviderResponse.StreamChunk> heldFinish = new AtomicReference<>();
            Supplier<Optional<Usage>> usage = () -> Optional.ofNullable(latestUsage.get()).map(GeminiMessages::toUsage);
            Supplier<Optional<ProviderResponse.StreamChunk>> finished = () -> Optional.ofNullable(heldFinish.getAndSet(null))
                    .map(held -> ending(held, held.finishReason(), usage.get()));
            return responses.<List<ProviderResponse.StreamChunk>>map(chunk -> {
                if (chunk.usageMetadata() != null) {
                    latestUsage.set(chunk.usageMetadata());
                }
                requireAnAnswer(chunk, latestUsage.get());
                boolean hasUsage = chunk.usageMetadata() != null;
                if (!hasCandidates(chunk)) {
                    return hasUsage ? finished.get().stream().toList() : List.of();
                }
                var candidate = chunk.candidates().get(0);
                List<WireGeminiPart> parts = partsOf(candidate);
                List<ToolCallDelta> toolCallDeltas = parts.stream()
                        .filter(part -> part.functionCall() != null)
                        .map(part -> toToolCallDelta(toolCallOrdinal.getAndIncrement(), part.functionCall()))
                        .toList();
                var content = new ProviderResponse.StreamChunk(responseId, index.getAndIncrement(), replyText(parts), false, toolCallDeltas, null, null,
                        thoughtText(parts).map(text -> ThinkingBlock.thinking(text, null)).orElse(null));
                Optional<ProviderResponse.StreamChunk> notLastAfterAll = Optional.ofNullable(heldFinish.getAndSet(null));
                Optional<String> reason = Optional.ofNullable(candidate.finishReason()).map(GeminiMessages::mapFinishReason)
                        .or(() -> notLastAfterAll.map(ProviderResponse.StreamChunk::finishReason))
                        .map(said -> toolCallOrdinal.get() > 0 ? "tool_calls" : said);
                if (reason.isPresent() && !hasUsage) {
                    heldFinish.set(ending(content, reason.get(), Optional.empty()));
                }
                Optional<ProviderResponse.StreamChunk> now = reason.isEmpty() ? Optional.of(content)
                        : hasUsage ? Optional.of(ending(content, reason.get(), usage.get())) : Optional.empty();
                return Stream.concat(notLastAfterAll.map(GeminiMessages::notEnding).stream(), now.stream()).toList();
            }).flatMapIterable(ready -> ready).concatWith(Mono.defer(() -> Mono.justOrEmpty(finished.get())));
        });
    }

    private static ProviderResponse.StreamChunk ending(ProviderResponse.StreamChunk chunk, String finishReason, Optional<Usage> usage) {
        return new ProviderResponse.StreamChunk(chunk.id(), chunk.index(), chunk.deltaContent(), true, chunk.toolCallDeltas(), finishReason,
                usage.orElse(null), chunk.thinkingDelta());
    }

    private static ProviderResponse.StreamChunk notEnding(ProviderResponse.StreamChunk chunk) {
        return new ProviderResponse.StreamChunk(chunk.id(), chunk.index(), chunk.deltaContent(), false, chunk.toolCallDeltas(), null, null,
                chunk.thinkingDelta());
    }

    private static WireGeminiSystemInstruction systemInstruction(List<ChatMessage> messages) {
        String systemText = messages.stream()
                .filter(m -> "system".equals(m.role()))
                .map(ChatMessage::content)
                .collect(Collectors.joining("\n"));
        return systemText.isBlank() ? null : new WireGeminiSystemInstruction(List.of(new WireGeminiPart(systemText)));
    }

    private static WireGeminiGenerationConfig generationConfig(ChatCompletionRequest request) {
        var options = request.options();
        ResponseFormat format = request.responseFormat();
        if (request.temperature() == null && options.isEmpty() && request.thinking() == null && format instanceof ResponseFormat.Text) {
            return null;
        }
        return new WireGeminiGenerationConfig(
                request.temperature(), options.maxTokens(), options.stop(), options.topP(), options.topK(), options.seed(),
                options.frequencyPenalty(), options.presencePenalty(),
                request.thinking() == null ? null : new WireGeminiThinkingConfig(request.thinking().budgetTokens(), true),
                format instanceof ResponseFormat.Text ? null : "application/json",
                format instanceof ResponseFormat.JsonSchema schema ? GeminiSchemaConversion.responseSchema(schema.schemaJson()) : null);
    }

    private static List<WireGeminiPart> partsOf(WireGeminiCandidate candidate) {
        return candidate.content() == null || candidate.content().parts() == null ? List.of() : candidate.content().parts();
    }

    private static Optional<String> thoughtText(List<WireGeminiPart> parts) {
        String thoughts = parts.stream()
                .filter(part -> part.text() != null && Boolean.TRUE.equals(part.thought()))
                .map(WireGeminiPart::text)
                .collect(Collectors.joining());
        return thoughts.isEmpty() ? Optional.empty() : Optional.of(thoughts);
    }

    private static String replyText(List<WireGeminiPart> parts) {
        return parts.stream()
                .filter(part -> part.text() != null && !Boolean.TRUE.equals(part.thought()))
                .map(WireGeminiPart::text)
                .collect(Collectors.joining());
    }

    private static ToolCall toToolCall(int ordinal, WireGeminiFunctionCall call) {
        String id = call.id() != null && !call.id().isBlank() ? call.id() : "call_" + ordinal + "_" + call.name();
        String arguments = call.args() == null || call.args().isNull() ? "{}" : call.args().toString();
        return new ToolCall(id, "function", call.name(), arguments);
    }

    private static ToolCallDelta toToolCallDelta(int ordinal, WireGeminiFunctionCall functionCall) {
        ToolCall call = toToolCall(ordinal, functionCall);
        return new ToolCallDelta(ordinal, call.id(), call.functionName(), call.argumentsJson());
    }

    private static Usage toUsage(WireGeminiUsageMetadata usageMeta) {
        int prompt = usageMeta.promptTokenCount() != null ? usageMeta.promptTokenCount() : 0;
        int cached = usageMeta.cachedContentTokenCount() != null ? usageMeta.cachedContentTokenCount() : 0;
        int completion = (usageMeta.candidatesTokenCount() != null ? usageMeta.candidatesTokenCount() : 0)
                + (usageMeta.thoughtsTokenCount() != null ? usageMeta.thoughtsTokenCount() : 0);
        return Usage.withCache(prompt - cached, completion, 0, cached);
    }

    private static String mapFinishReason(String geminiFinishReason) {
        if (geminiFinishReason == null) {
            return null;
        }
        if (BLOCKED.contains(geminiFinishReason)) {
            return "content_filter";
        }
        return switch (geminiFinishReason) {
            case "MAX_TOKENS" -> "length";
            default -> "stop";
        };
    }
}
