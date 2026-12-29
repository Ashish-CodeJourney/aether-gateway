package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.providers.ParameterSupport;
import com.aether.gateway.providers.openai.wire.WireUsage;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.ToolCallNumbering;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.providers.openai.wire.WireChatCompletionRequest;
import com.aether.gateway.providers.openai.wire.WireChatCompletionResponse;
import com.aether.gateway.providers.openai.wire.WireChatMessage;
import com.aether.gateway.providers.openai.wire.WireRequestMessage;
import com.aether.gateway.core.domain.Attachment;
import java.util.Map;
import java.util.stream.Stream;
import com.aether.gateway.providers.openai.wire.WireFunctionCall;
import com.aether.gateway.providers.openai.wire.WireStreamChoice;
import com.aether.gateway.providers.openai.wire.WireStreamChunkResponse;
import com.aether.gateway.providers.openai.wire.WireStreamOptions;
import com.aether.gateway.providers.openai.wire.WireToolCall;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.providers.ReportedErrors;
import com.aether.gateway.providers.UpstreamFailures;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Domain to OpenAI chat-completions wire shape and back, shared by every
 * adapter that speaks that shape (the generic OpenAI-compatible adapter
 * and the mock provider's). Tool definitions, {@code tool_choice} and
 * tool-call arguments are relayed as opaque JSON, never reinterpreted.
 */
public final class OpenAiWireMapping {

    private static final JsonMapper RAW_JSON = JsonMapper.builder().build();
    private static final JsonMapper SNAKE_CASE = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();
    private static final String DONE = "[DONE]";
    private static final String CONTENT_FILTER = "content_filter";
    private static final String ERROR = "error";

    private OpenAiWireMapping() {
    }

    /** An error object need not come with the fields of an answer, so a number that is missing is not a parse error. */
    public static JsonMapper mapper() {
        return SNAKE_CASE;
    }

    /** Not sent for an adapter that has not declared what its provider takes. */
    private static final ParameterSupport UNDECLARED = ParameterSupport.ignoring(RequestParameter.TOP_K, RequestParameter.FREQUENCY_PENALTY,
            RequestParameter.PRESENCE_PENALTY, RequestParameter.LOGIT_BIAS, RequestParameter.PARALLEL_TOOL_CALLS);

    /**
     * The request without {@code top_k}, the penalties, {@code logit_bias}
     * and {@code parallel_tool_calls}. All but {@code top_k}, which this
     * method never sent, are what {@link com.aether.gateway.core.port.ProviderAdapter#ignoredParameters}
     * reports unless an adapter overrides it. An adapter whose provider
     * takes them passes a {@link ParameterSupport} instead, and reports
     * {@link ParameterSupport#ignoredIn}.
     */
    public static WireChatCompletionRequest toWireRequest(ChatCompletionRequest request, boolean stream) {
        return toWireRequest(request, stream, UNDECLARED);
    }

    /** Every parameter of the request that {@code parameters} says the provider takes, under OpenAI's name. */
    public static WireChatCompletionRequest toWireRequest(ChatCompletionRequest asked, boolean stream, ParameterSupport parameters) {
        ChatCompletionRequest request = parameters.fit(asked);
        List<WireRequestMessage> messages = request.messages().stream()
                .map(OpenAiWireMapping::toWireMessage)
                .toList();
        List<JsonNode> tools = request.tools().stream()
                .map(RAW_JSON::readTree)
                .toList();
        JsonNode toolChoice = request.toolChoice() == null ? null : RAW_JSON.readTree(request.toolChoice());
        WireStreamOptions streamOptions = stream ? new WireStreamOptions(true) : null;
        String reasoningEffort = request.thinking() == null ? null : request.thinking().effort();
        GenerationOptions options = request.options();
        boolean reasoning = request.thinking() != null;
        return new WireChatCompletionRequest(request.model(), messages, stream, tools, toolChoice, streamOptions, reasoningEffort,
                request.temperature(),
                reasoning ? null : options.maxTokens(),
                reasoning ? options.maxTokens() : null,
                options.stop(), options.topP(), options.seed(), responseFormat(request.responseFormat()),
                options.topK(), options.frequencyPenalty(), options.presencePenalty(), options.logitBias(),
                options.parallelToolCalls(), null);
    }

    private static WireRequestMessage toWireMessage(ChatMessage message) {
        List<WireToolCall> toolCalls = message.toolCalls().stream()
                .map(call -> new WireToolCall(null, call.id(), call.type(), new WireFunctionCall(call.functionName(), call.argumentsJson())))
                .toList();
        // OpenAI's own convention for an assistant turn that only calls tools.
        String content = message.content().isEmpty() && !toolCalls.isEmpty() ? null : message.content();
        if (message.attachments().isEmpty()) {
            return new WireRequestMessage(message.role(), content, toolCalls, message.toolCallId());
        }
        Stream<Map<String, Object>> attachments = message.attachments().stream().map(OpenAiWireMapping::contentPart);
        Stream<Map<String, Object>> text = message.content().isEmpty()
                ? Stream.empty()
                : Stream.of(Map.of("type", "text", "text", message.content()));
        return new WireRequestMessage(message.role(), Stream.concat(attachments, text).toList(), toolCalls, message.toolCallId());
    }

    private static Map<String, Object> contentPart(Attachment attachment) {
        if (attachment.kind() == Attachment.Kind.IMAGE) {
            return Map.of("type", "image_url", "image_url", Map.of("url", attachment.toDataUrl()));
        }
        return Map.of("type", "file", "file", Map.of("filename", "document.pdf", "file_data", attachment.toDataUrl()));
    }

    /** The completion in a 200's body, unless the body says that the provider failed or its filter blocked the answer. */
    public static ProviderResponse.Completion completion(WireChatCompletionResponse wire) {
        ReportedErrors.requireNone(UpstreamFailures.requireBody(wire).error());
        if (wire.choices() != null) {
            wire.choices().forEach(choice -> {
                requireNoError(choice.finishReason());
                blocked(choice.finishReason(), choice.contentFilterResults()).ifPresent(block -> {
                    throw block.withUsage(Optional.ofNullable(wire.usage()).map(OpenAiWireMapping::toUsage)).asStreamException();
                });
            });
        }
        return UpstreamFailures.completion(toDomainResponse(wire));
    }

    private static Optional<UpstreamFailure> blocked(String finishReason, JsonNode contentFilterResults) {
        return CONTENT_FILTER.equals(finishReason)
                ? Optional.of(UpstreamFailure.contentFiltered(ReportedErrors.filteredCategories(contentFilterResults)))
                : Optional.empty();
    }

    private static void requireNoError(String finishReason) {
        if (ERROR.equals(finishReason)) {
            throw UpstreamFailure.httpStatus(500, "The provider finished the answer with an error").asStreamException();
        }
    }

    public static ChatCompletionResponse toDomainResponse(WireChatCompletionResponse wire) {
        List<ChatCompletionChoice> choices = wire.choices().stream()
                .map(c -> new ChatCompletionChoice(c.index(), toDomainMessage(c.message()), c.finishReason()))
                .toList();
        Usage usage = toUsage(wire.usage());
        return new ChatCompletionResponse(wire.id(), wire.object(), wire.created(), wire.model(), choices, usage);
    }

    private static ChatMessage toDomainMessage(WireChatMessage wire) {
        List<ToolCall> toolCalls = wire.toolCalls() == null ? List.of() : wire.toolCalls().stream()
                .map(call -> new ToolCall(call.id(), call.type(), call.function().name(), call.function().arguments()))
                .toList();
        return new ChatMessage(wire.role(), wire.content() == null ? "" : wire.content(), toolCalls, wire.toolCallId());
    }

    /**
     * The chunks of a stream of server-sent events. It is complete once
     * a choice has a finish reason or the server sends {@code [DONE]};
     * some compatible servers leave out one or the other.
     */
    public static Flux<ProviderResponse.StreamChunk> streamChunks(Flux<ServerSentEvent<String>> events, String responseId) {
        return Flux.defer(() -> {
            AtomicBoolean done = new AtomicBoolean();
            Flux<WireStreamChunkResponse> wireChunks = events
                    .filter(event -> event.data() != null)
                    .takeWhile(event -> {
                        done.set(DONE.equals(event.data()));
                        return !done.get();
                    })
                    .map(event -> SNAKE_CASE.readValue(event.data(), WireStreamChunkResponse.class));
            return toStreamChunks(wireChunks, responseId, done::get);
        });
    }

    /**
     * With {@code stream_options.include_usage}, the server follows the
     * finish chunk with one more chunk carrying {@code usage} and empty
     * {@code choices}. The finish chunk is therefore held back until the
     * stream ends, so it can still be the last chunk and carry that usage;
     * the usage-only chunk itself is never relayed. An answer the content
     * filter blocked fails at the end too, with the usage reported for it.
     */
    public static Flux<ProviderResponse.StreamChunk> toStreamChunks(Flux<WireStreamChunkResponse> wireChunks, String responseId) {
        return toStreamChunks(wireChunks, responseId, () -> false);
    }

    private static Flux<ProviderResponse.StreamChunk> toStreamChunks(
            Flux<WireStreamChunkResponse> wireChunks, String responseId, BooleanSupplier saidDone) {
        AtomicInteger index = new AtomicInteger(0);
        AtomicReference<ProviderResponse.StreamChunk> heldFinish = new AtomicReference<>();
        AtomicReference<Usage> usage = new AtomicReference<>();
        AtomicReference<UpstreamFailure> block = new AtomicReference<>();
        ToolCallNumbering numbering = new ToolCallNumbering();

        Flux<ProviderResponse.StreamChunk> relayed = wireChunks.handle((wire, sink) -> {
            ReportedErrors.requireNone(wire.error());
            if (wire.usage() != null) {
                usage.set(toUsage(wire.usage()));
            }
            if (wire.choices() == null || wire.choices().isEmpty() || block.get() != null) {
                return;
            }
            var choice = wire.choices().get(0);
            requireNoError(choice.finishReason());
            blocked(choice.finishReason(), choice.contentFilterResults()).ifPresent(block::set);
            if (block.get() != null) {
                return;
            }
            var chunk = toStreamChunk(choice, responseId, index.getAndIncrement(), numbering);
            if (chunk.last()) {
                heldFinish.set(chunk);
            } else {
                sink.next(chunk);
            }
        });
        Supplier<ProviderStreamException> blocked = () -> block.get().withUsage(Optional.ofNullable(usage.get())).asStreamException();
        return relayed
                .concatWith(Mono.defer(() -> block.get() == null ? Mono.empty() : Mono.error(blocked.get())))
                .onErrorMap(failure -> block.get() != null, failure -> blocked.get())
                .concatWith(Mono.fromSupplier(() -> withUsage(
                        heldFinish.get() == null && saidDone.getAsBoolean() && index.get() > 0
                                ? new ProviderResponse.StreamChunk(responseId, index.get(), "", true)
                                : heldFinish.get(),
                        usage.get())));
    }

    private static ProviderResponse.StreamChunk withUsage(ProviderResponse.StreamChunk chunk, Usage usage) {
        if (chunk == null) {
            return null;
        }
        return new ProviderResponse.StreamChunk(
                chunk.id(), chunk.index(), chunk.deltaContent(), chunk.last(), chunk.toolCallDeltas(), chunk.finishReason(), usage);
    }

    private static ProviderResponse.StreamChunk toStreamChunk(WireStreamChoice choice, String responseId, int index, ToolCallNumbering numbering) {
        var delta = choice.delta();
        String content = delta != null && delta.content() != null ? delta.content() : "";
        List<ToolCallDelta> toolCallDeltas = delta == null || delta.toolCalls() == null ? List.of() : delta.toolCalls().stream()
                .map(OpenAiWireMapping::toToolCallDelta)
                .map(numbering::numbered)
                .toList();
        return new ProviderResponse.StreamChunk(
                responseId, index, content, choice.finishReason() != null, toolCallDeltas, choice.finishReason());
    }

    /** Some compatible servers send no index; {@link ToolCallNumbering} then tells the calls apart by their ids. */
    private static ToolCallDelta toToolCallDelta(WireToolCall fragment) {
        WireFunctionCall function = fragment.function();
        return new ToolCallDelta(
                fragment.index() == null ? 0 : fragment.index(),
                fragment.id(),
                function == null ? null : function.name(),
                function == null ? null : function.arguments());
    }

    private static Usage toUsage(WireUsage usage) {
        int cached = usage.cachedTokens();
        return Usage.withCache(usage.promptTokens() - cached, usage.completionTokens(), 0, cached);
    }

    private static JsonNode responseFormat(ResponseFormat format) {
        return switch (format) {
            case ResponseFormat.Text ignored -> null;
            case ResponseFormat.JsonObject ignored -> RAW_JSON.createObjectNode().put("type", "json_object");
            case ResponseFormat.JsonSchema schema -> {
                var node = RAW_JSON.createObjectNode().put("type", "json_schema");
                node.putObject("json_schema")
                        .put("name", schema.name())
                        .put("strict", schema.strict())
                        .set("schema", RAW_JSON.readTree(schema.schemaJson()));
                yield node;
            }
        };
    }
}
