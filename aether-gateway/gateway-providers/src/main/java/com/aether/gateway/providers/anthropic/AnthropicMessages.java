package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.providers.GuardrailIntervention;
import com.aether.gateway.providers.ReportedErrors;
import com.aether.gateway.providers.ParameterSupport;
import com.aether.gateway.providers.UpstreamFailures;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicTool;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicContentBlock;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicRequest;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicResponse;
import com.aether.gateway.providers.anthropic.wire.WireAnthropicUsage;
import com.aether.gateway.providers.anthropic.wire.WireThinking;
import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

public final class AnthropicMessages {

    public static final String JSON_OUTPUT_TOOL = "aether_json_output";
    public static final String RESPONSE_FORMAT_NOT_SUPPORTED = "response_format_not_supported";
    private static final String REFUSAL = "refusal";
    static final String GUARDRAIL_INTERVENED = "INTERVENED";
    private static final String OUTPUT_TOOL_DESCRIPTION = "Return the answer by calling this tool with JSON that matches its input schema.";

    private static final JsonMapper MAPPER = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .changeDefaultPropertyInclusion(incl -> incl.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    private AnthropicMessages() {
    }

    public static JsonMapper mapper() {
        return MAPPER;
    }

    /** @deprecated every provider follows {@link FailureClassifier#isRetryable(int)}; kept for callers of the old per-provider rule. */
    @Deprecated
    public static boolean isRetryable(int status) {
        return FailureClassifier.isRetryable(status);
    }

    /**
     * The completion a Messages response carries. A body with no
     * {@code content} array is not a Messages response, whatever its
     * status said.
     */
    public static ProviderResponse.Completion completion(WireAnthropicResponse wire) {
        ReportedErrors.requireNone(UpstreamFailures.requireBody(wire).error());
        Optional<Usage> usage = reported(wire.usage());
        requireNotRefused(wire.stopReason(), wire.stopDetails(), usage);
        boolean withheld = wire.content() == null;
        guardrailIntervention(wire.guardrailAction(), wire.guardrailTrace())
                .ifPresent(did -> requireNotBlocked(withheld ? GuardrailIntervention.BLOCKED : did, usage));
        if (withheld) {
            throw UpstreamFailures.unusable("The provider's response has no content");
        }
        return UpstreamFailures.completion(toDomainResponse(wire));
    }

    /** Claude's own refusal. */
    static void requireNotRefused(String stopReason, JsonNode stopDetails, Optional<Usage> usage) {
        if (REFUSAL.equals(stopReason)) {
            throw UpstreamFailure.contentFiltered(Optional.ofNullable(stopDetails)
                    .map(details -> details.path("category").asString(null))).withUsage(usage).asStreamException();
        }
    }

    static void requireNotBlocked(GuardrailIntervention intervention, Optional<Usage> usage) {
        if (intervention == GuardrailIntervention.BLOCKED) {
            throw UpstreamFailure.contentFiltered(Optional.of("guardrail_intervened")).withUsage(usage).asStreamException();
        }
    }

    /** What a Bedrock guardrail did to the answer, when Bedrock says that one intervened. */
    private static Optional<GuardrailIntervention> guardrailIntervention(String action, JsonNode trace) {
        return GUARDRAIL_INTERVENED.equals(action) ? Optional.of(GuardrailIntervention.in(trace)) : Optional.empty();
    }

    static Optional<Usage> reported(WireAnthropicUsage usage) {
        return Optional.ofNullable(usage).filter(counts -> !counts.isEmpty()).map(WireAnthropicUsage::toUsage);
    }

    /** What a Claude model takes of a request's optional parameters, wherever it is served through the Messages API. */
    public static ParameterSupport parameters() {
        return ClaudeParameters.MESSAGES_API;
    }

    public static WireAnthropicRequest toWireRequest(ChatCompletionRequest request, int maxTokens, boolean stream) {
        return toWireRequest(request, maxTokens, 0, stream);
    }

    public static WireAnthropicRequest toWireRequest(
            ChatCompletionRequest asked, int maxTokens, int autoCacheSystemMinChars, boolean stream) {
        ChatCompletionRequest request = parameters().fit(asked);
        ThinkingConfig thinking = request.thinking();
        GenerationOptions options = request.options();
        int outputTokens = options.maxTokens() != null ? options.maxTokens() : maxTokens;
        return new WireAnthropicRequest(
                null,
                request.model(),
                AnthropicRequestTranslation.messages(request.messages()),
                thinking == null ? outputTokens : outputTokens + thinking.budgetTokens(),
                AnthropicRequestTranslation.system(request.messages(), autoCacheSystemMinChars),
                stream,
                outputTool(request.responseFormat()).map(List::of).orElseGet(() -> AnthropicRequestTranslation.tools(request.tools())),
                outputTool(request.responseFormat()).isPresent()
                        ? MAPPER.createObjectNode().put("type", "tool").put("name", JSON_OUTPUT_TOOL)
                        : AnthropicRequestTranslation.toolChoice(request),
                thinking == null ? null : WireThinking.enabled(thinking.budgetTokens()),
                request.temperature(),
                options.stop().isEmpty() ? null : options.stop(),
                options.topP(),
                options.topK());
    }

    public static Optional<String> unsupportedResponseFormat(ChatCompletionRequest request) {
        if (request.responseFormat() instanceof ResponseFormat.Text) {
            return Optional.empty();
        }
        if (request.thinking() != null) {
            return Optional.of("A JSON response_format cannot be combined with extended thinking on Anthropic-family providers, "
                    + "which do not allow a forced tool while thinking; drop one of them or route to another provider");
        }
        if (!request.tools().isEmpty()) {
            return Optional.of("A JSON response_format cannot be combined with tools on Anthropic-family providers; "
                    + "drop one of them or route to another provider");
        }
        return Optional.empty();
    }

    private static Optional<WireAnthropicTool> outputTool(ResponseFormat format) {
        return switch (format) {
            case ResponseFormat.Text ignored -> Optional.empty();
            case ResponseFormat.JsonObject ignored -> Optional.of(new WireAnthropicTool(
                    JSON_OUTPUT_TOOL, OUTPUT_TOOL_DESCRIPTION, MAPPER.createObjectNode().put("type", "object"), null));
            case ResponseFormat.JsonSchema schema -> Optional.of(new WireAnthropicTool(
                    JSON_OUTPUT_TOOL, OUTPUT_TOOL_DESCRIPTION, MAPPER.readTree(schema.schemaJson()), null));
        };
    }

    public static ChatCompletionResponse toDomainResponse(WireAnthropicResponse wire) {
        List<WireAnthropicContentBlock> blocks = wire.content() == null ? List.of() : wire.content();
        Optional<String> jsonOutput = blocks.stream()
                .filter(block -> "tool_use".equals(block.type()) && JSON_OUTPUT_TOOL.equals(block.name()))
                .map(block -> block.input() == null ? "{}" : block.input().toString())
                .findFirst();
        String text = jsonOutput.orElseGet(() -> blocks.stream()
                .filter(block -> "text".equals(block.type()))
                .map(WireAnthropicContentBlock::text)
                .collect(Collectors.joining()));
        List<ToolCall> toolCalls = blocks.stream()
                .filter(block -> "tool_use".equals(block.type()) && !JSON_OUTPUT_TOOL.equals(block.name()))
                .map(block -> new ToolCall(block.id(), "function", block.name(), block.input() == null ? "{}" : block.input().toString()))
                .toList();
        List<ThinkingBlock> thinking = blocks.stream()
                .flatMap(block -> toThinkingBlock(block).stream())
                .toList();
        var choice = new ChatCompletionChoice(
                0, new ChatMessage("assistant", text, toolCalls, null, null, thinking),
                finishReason(guardrailIntervention(wire.guardrailAction(), wire.guardrailTrace()),
                        mapStopReason(wire.stopReason(), jsonOutput.isPresent())));
        Usage usage = (wire.usage() == null ? WireAnthropicUsage.NONE : wire.usage()).toUsage();
        return new ChatCompletionResponse(
                wire.id(), "chat.completion", System.currentTimeMillis() / 1000,
                wire.model(), List.of(choice), usage);
    }

    private static Optional<ThinkingBlock> toThinkingBlock(WireAnthropicContentBlock block) {
        return switch (block.type()) {
            case "thinking" -> Optional.of(ThinkingBlock.thinking(block.thinking(), block.signature()));
            case "redacted_thinking" -> Optional.of(ThinkingBlock.redacted(block.data()));
            default -> Optional.empty();
        };
    }

    /** An answer a guardrail changed, without a trace that says how, is marked as filtered: it may be the guardrail's own text. */
    static String finishReason(Optional<GuardrailIntervention> guardrail, String otherwise) {
        return guardrail.filter(GuardrailIntervention.UNKNOWN::equals).map(unknown -> "content_filter").orElse(otherwise);
    }

    /** JSON output is asked for as a tool call, which the caller must not see: such an answer ends as a text does. */
    static String mapStopReason(String stopReason, boolean jsonOutput) {
        String mapped = mapStopReason(stopReason);
        return jsonOutput && (mapped == null || "tool_calls".equals(mapped)) ? "stop" : mapped;
    }

    private static String mapStopReason(String stopReason) {
        if (stopReason == null) {
            return null;
        }
        return switch (stopReason) {
            case "max_tokens", "model_context_window_exceeded" -> "length";
            case "tool_use" -> "tool_calls";
            case REFUSAL -> "content_filter";
            default -> "stop";
        };
    }
}
