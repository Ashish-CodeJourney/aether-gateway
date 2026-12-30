package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ResponseFormat;
import com.aether.gateway.core.domain.ThinkingBlock;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.testkit.Operation;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Format version 2: how an interaction maps to and from JSON. Field
 * names are those of the gateway's domain types, in camelCase, and the
 * order fields are written in is fixed here. A field at its default
 * (null, an empty list, one attempt, text response format) is left out.
 *
 * <p>Version 2 added {@code frequencyPenalty}, {@code presencePenalty},
 * {@code logitBias} and {@code parallelToolCalls} to a request, and
 * {@code ignoredParameters} to an interaction. Version 1 is read by the
 * same code, which leaves those fields unread, and so refused. Whether a
 * request was strict is not stored: it says where the gateway may send
 * the request, not what the provider is asked.
 *
 * <p>JSON the gateway carries as opaque text is stored in two ways. In a
 * request (tool definitions, tool choice, a response schema) it is
 * embedded as JSON with sorted keys, so it reads and diffs well and does
 * not depend on the order the application serialised it in. A tool
 * call's arguments stay a string, exactly as the provider produced them,
 * because the application receives them byte for byte.
 */
final class InteractionCodec {

    private static final int PARAMETERS_ADDED_IN = 2;

    /** Embedded JSON sits several levels down in a cassette, and the whole file must stay within the reader's limit. */
    private static final int EMBEDDED_MAX_DEPTH = Json.MAX_DEPTH - 8;

    /** Builds a JSON object, leaving out members that have no value. */
    private static final class Members {
        private final Map<String, Object> members = new LinkedHashMap<>();

        Members with(String key, Object value) {
            if (value != null) {
                members.put(key, value);
            }
            return this;
        }

        Members with(String key, Collection<?> elements) {
            return elements.isEmpty() ? this : with(key, (Object) new ArrayList<>(elements));
        }

        Members withNumber(String key, Number value) {
            if (value == null) {
                return this;
            }
            return with(key, (Object) (value instanceof Double || value instanceof Float ? Json.Num.of(value.doubleValue()) : Json.Num.of(value.longValue())));
        }

        Members withAll(Map<String, Object> others) {
            members.putAll(others);
            return this;
        }

        Map<String, Object> build() {
            return members;
        }
    }

    private InteractionCodec() {
    }

    static Map<String, Object> encode(RecordedInteraction interaction) {
        Members members = new Members()
                .with("provider", interaction.provider())
                .with("operation", name(interaction.operation()));
        return switch (interaction) {
            case RecordedInteraction.Chat chat -> members
                    .with("request", request(new AskedRequest(chat.request(), chat.uncheckedOptions())))
                    .with("ignoredParameters", RequestParameter.wireNames(chat.ignoredParameters()))
                    .withAll(outcome(chat.response()))
                    .withNumber("latencyMs", millisOrNull(chat.latency()))
                    .build();
            case RecordedInteraction.Stream stream -> members
                    .with("request", request(new AskedRequest(stream.request(), stream.uncheckedOptions())))
                    .with("ignoredParameters", RequestParameter.wireNames(stream.ignoredParameters()))
                    .with("chunks", stream.chunks().stream().map(InteractionCodec::chunk).toList())
                    .withAll(end(stream.end()))
                    .with("delaysMs", stream.chunkDelays().stream().map(delay -> Json.Num.of(delay.toMillis())).toList())
                    .build();
            case RecordedInteraction.Embedding embedding -> members
                    .with("request", request(embedding.request()))
                    .withAll(outcome(embedding.outcome()))
                    .withNumber("latencyMs", millisOrNull(embedding.latency()))
                    .build();
        };
    }

    static RecordedInteraction decode(Object value, String path) {
        return decode(Fields.of(value, path));
    }

    static RecordedInteraction decode(Fields fields) {
        String provider = fields.string("provider");
        Operation operation = operation(fields);
        Fields request = fields.object("request");
        RecordedInteraction decoded = switch (operation) {
            case CHAT -> new RecordedInteraction.Chat(provider, chatRequest(request, false), chatOutcome(fields), latency(fields),
                    ignoredParameters(fields), uncheckedOptions(request));
            case STREAM -> stream(provider, chatRequest(request, true), uncheckedOptions(request), fields);
            case EMBEDDING -> new RecordedInteraction.Embedding(provider, embeddingRequest(request), embeddingOutcome(fields), latency(fields));
        };
        fields.done();
        return decoded;
    }

    static Map<String, Object> request(AskedRequest asked) {
        ChatCompletionRequest request = asked.request();
        GenerationOptions options = request.options();
        Map<String, Number> unchecked = asked.uncheckedOptions();
        return new Members()
                .with("model", request.model())
                .with("messages", request.messages().stream().map(InteractionCodec::message).toList())
                .with("tools", request.tools().stream().map(InteractionCodec::embedded).toList())
                .with("toolChoice", request.toolChoice() == null ? null : embedded(request.toolChoice()))
                .withNumber("temperature", request.temperature())
                .withNumber("maxTokens", unchecked.getOrDefault("maxTokens", options.maxTokens()))
                .with("stop", options.stop())
                .withNumber("topP", unchecked.getOrDefault("topP", options.topP()))
                .withNumber("topK", unchecked.getOrDefault("topK", options.topK()))
                .withNumber("seed", options.seed())
                .withNumber("frequencyPenalty", unchecked.getOrDefault("frequencyPenalty", options.frequencyPenalty()))
                .withNumber("presencePenalty", unchecked.getOrDefault("presencePenalty", options.presencePenalty()))
                .with("logitBias", logitBias(options.logitBias()))
                .with("parallelToolCalls", options.parallelToolCalls())
                .with("thinking", request.thinking() == null ? null : new Members().withNumber("budgetTokens", request.thinking().budgetTokens()).build())
                .with("responseFormat", responseFormat(request.responseFormat()))
                .build();
    }

    private static Map<String, Object> logitBias(Map<String, Integer> bias) {
        if (bias.isEmpty()) {
            return null;
        }
        Members members = new Members();
        bias.forEach(members::withNumber);
        return members.build();
    }

    static Map<String, Object> request(EmbeddingRequest request) {
        return new Members()
                .with("model", request.model())
                .with("inputs", request.inputs())
                .withNumber("dimensions", request.dimensions())
                .build();
    }

    static String name(Operation operation) {
        return operation.name().toLowerCase(Locale.ROOT);
    }

    private static Object embedded(String jsonText) {
        try {
            return Json.sorted(Json.parse(jsonText, EMBEDDED_MAX_DEPTH));
        } catch (Json.SyntaxException notJson) {
            return jsonText;
        }
    }

    private static Map<String, Object> responseFormat(ResponseFormat format) {
        return switch (format) {
            case ResponseFormat.Text text -> null;
            case ResponseFormat.JsonObject object -> new Members().with("type", "json_object").build();
            case ResponseFormat.JsonSchema schema -> new Members()
                    .with("type", "json_schema")
                    .with("name", schema.name())
                    .with("schema", embedded(schema.schemaJson()))
                    .with("strict", (Object) schema.strict())
                    .build();
        };
    }

    private static Map<String, Object> message(ChatMessage message) {
        return new Members()
                .with("role", message.role())
                .with("content", message.content())
                .with("toolCalls", message.toolCalls().stream().map(InteractionCodec::toolCall).toList())
                .with("toolCallId", message.toolCallId())
                .with("cacheControl", message.cacheControl() == null ? null : new Members()
                        .with("type", message.cacheControl().type())
                        .with("ttl", message.cacheControl().ttl())
                        .build())
                .with("thinking", message.thinkingBlocks().stream().map(InteractionCodec::thinkingBlock).toList())
                .with("attachments", message.attachments().stream().map(InteractionCodec::attachment).toList())
                .build();
    }

    private static Map<String, Object> toolCall(ToolCall call) {
        return new Members()
                .with("id", call.id())
                .with("type", "function".equals(call.type()) ? null : call.type())
                .with("name", call.functionName())
                .with("arguments", call.argumentsJson())
                .build();
    }

    private static Map<String, Object> thinkingBlock(ThinkingBlock block) {
        return new Members()
                .with("type", block.type())
                .with("thinking", block.thinking())
                .with("signature", block.signature())
                .with("data", block.data())
                .build();
    }

    private static Map<String, Object> attachment(Attachment attachment) {
        return new Members()
                .with("kind", attachment.kind().name().toLowerCase(Locale.ROOT))
                .with("mediaType", attachment.mediaType())
                .with("data", attachment.data())
                .with("url", attachment.url())
                .build();
    }

    private static Map<String, Object> outcome(ProviderResponse response) {
        return switch (response) {
            case ProviderResponse.Completion completion -> Map.of("response", completion(completion));
            case ProviderResponse.ProviderError error -> Map.of("error", error(error));
            case ProviderResponse.StreamChunk chunk -> throw new IllegalArgumentException("a chat interaction cannot hold a stream chunk");
        };
    }

    private static Map<String, Object> outcome(EmbeddingOutcome outcome) {
        return switch (outcome) {
            case EmbeddingOutcome.Success success -> Map.of("response", new Members()
                    .with("model", success.response().model())
                    .with("data", success.response().data().stream().map(InteractionCodec::embedding).toList())
                    .withNumber("promptTokens", success.response().promptTokens())
                    .with("servedBy", success.servedByProvider())
                    .with("servedModel", success.servedModel())
                    .withNumber("attempts", success.upstreamAttempts() == 1 ? null : success.upstreamAttempts())
                    .with("failoverChain", success.failoverChain())
                    .build());
            case EmbeddingOutcome.Failure failure -> Map.of("error", error(failure.error()));
        };
    }

    private static Map<String, Object> embedding(Embedding embedding) {
        return new Members()
                .withNumber("index", embedding.index())
                .with("vector", (Object) embedding.vector().stream().map(Json.Num::of).collect(Collectors.toCollection(ArrayList::new)))
                .build();
    }

    private static Map<String, Object> completion(ProviderResponse.Completion completion) {
        ChatCompletionResponse response = completion.response();
        return new Members()
                .with("id", response.id())
                .with("object", response.object())
                .withNumber("created", response.created())
                .with("model", response.model())
                .with("choices", response.choices().stream().map(choice -> new Members()
                        .withNumber("index", choice.index())
                        .with("message", message(choice.message()))
                        .with("finishReason", choice.finishReason())
                        .build()).toList())
                .with("usage", usage(response.usage()))
                .with("servedBy", completion.servedByProvider())
                .withNumber("attempts", completion.upstreamAttempts() == 1 ? null : completion.upstreamAttempts())
                .with("failoverChain", completion.failoverChain())
                .build();
    }

    private static Map<String, Object> usage(Usage usage) {
        if (usage == null) {
            return null;
        }
        return new Members()
                .withNumber("promptTokens", usage.promptTokens())
                .withNumber("completionTokens", usage.completionTokens())
                .withNumber("totalTokens", usage.totalTokens())
                .withNumber("cacheWriteTokens", usage.cacheWriteTokens() == 0 ? null : usage.cacheWriteTokens())
                .withNumber("cacheReadTokens", usage.cacheReadTokens() == 0 ? null : usage.cacheReadTokens())
                .build();
    }

    private static Map<String, Object> error(ProviderResponse.ProviderError error) {
        return new Members()
                .with("code", error.errorCode())
                .with("message", error.message())
                .withNumber("status", error.httpStatus())
                .with("retryable", (Object) error.retryable())
                .withNumber("attempts", error.upstreamAttempts() == 1 ? null : error.upstreamAttempts())
                .with("failoverChain", error.failoverChain())
                .build();
    }

    private static Map<String, Object> chunk(StreamChunk chunk) {
        return new Members()
                .with("id", chunk.id())
                .withNumber("index", chunk.index())
                .with("content", chunk.deltaContent())
                .with("last", chunk.last() ? Boolean.TRUE : null)
                .with("toolCalls", chunk.toolCallDeltas().stream().map(delta -> new Members()
                        .withNumber("index", delta.index())
                        .with("id", delta.id())
                        .with("name", delta.functionName())
                        .with("arguments", delta.argumentsFragment())
                        .build()).toList())
                .with("finishReason", chunk.finishReason())
                .with("usage", usage(chunk.usage()))
                .with("thinking", chunk.thinkingDelta() == null ? null : thinkingBlock(chunk.thinkingDelta()))
                .build();
    }

    private static Map<String, Object> end(StreamEnd end) {
        return switch (end) {
            case StreamEnd.Completed completed -> new Members().with("end", "completed").build();
            case StreamEnd.Cancelled cancelled -> new Members().with("end", "cancelled").build();
            case StreamEnd.ProviderFailure failure -> new Members()
                    .with("end", "failed")
                    .with("error", new Members()
                            .with("code", failure.code())
                            .with("message", failure.message())
                            .withNumber("status", failure.status())
                            .with("retryable", (Object) failure.retryable())
                            .build())
                    .build();
            case StreamEnd.OtherFailure failure -> new Members()
                    .with("end", "failed")
                    .with("error", new Members().with("exception", failure.exception()).with("message", failure.message()).build())
                    .build();
        };
    }

    private static Long millisOrNull(Duration latency) {
        return latency.isZero() ? null : latency.toMillis();
    }

    private static Operation operation(Fields fields) {
        String written = fields.string("operation");
        return Arrays.stream(Operation.values())
                .filter(operation -> name(operation).equals(written))
                .findFirst()
                .orElseThrow(() -> fields.mistyped("operation", "one of "
                        + Arrays.stream(Operation.values()).map(InteractionCodec::name).collect(Collectors.joining(", "))
                        + ", but is " + Json.quote(written)));
    }

    private static Duration wholeMillis(Fields fields, String key, Json.Num millis) {
        try {
            return Duration.ofMillis(millis.decimal().longValueExact());
        } catch (ArithmeticException fractional) {
            throw fields.mistyped(key, "an array of whole numbers");
        }
    }

    private static Duration latency(Fields fields) {
        return fields.optionalInteger("latencyMs").map(Duration::ofMillis).orElse(Duration.ZERO);
    }

    private static <T> T valid(Fields fields, java.util.function.Supplier<T> built) {
        try {
            return built.get();
        } catch (IllegalArgumentException | NullPointerException rejected) {
            throw new CassetteFormatException("Invalid value" + fields.here() + ": " + rejected.getMessage() + ".", rejected);
        }
    }

    private static <T> List<T> each(Fields fields, String key, BiFunction<Object, String, T> decoder) {
        List<Object> elements = fields.list(key);
        return IntStream.range(0, elements.size())
                .mapToObj(index -> decoder.apply(elements.get(index), fields.elementPath(key, index)))
                .toList();
    }

    private static <T> List<T> eachObject(Fields fields, String key, Function<Fields, T> decoder) {
        return each(fields, key, (element, path) -> {
            Fields member = fields.within(element, path);
            T decoded = decoder.apply(member);
            member.done();
            return decoded;
        });
    }

    private static <T> T inObject(Fields fields, Function<Fields, T> decoder) {
        T decoded = decoder.apply(fields);
        fields.done();
        return decoded;
    }

    private static String unembedded(Object value) {
        return Json.compact(value);
    }

    static ChatCompletionRequest chatRequest(Map<String, Object> request, boolean stream) {
        return chatRequest(Fields.of(request, "request"), stream);
    }

    private static ChatCompletionRequest chatRequest(Fields fields, boolean stream) {
        return inObject(fields, request -> {
            String model = request.string("model");
            List<ChatMessage> messages = eachObject(request, "messages", InteractionCodec::message);
            List<String> tools = each(request, "tools", (tool, path) -> unembedded(tool));
            String toolChoice = request.has("toolChoice") ? unembedded(request.raw("toolChoice")) : null;
            Double temperature = request.optionalDecimal("temperature").orElse(null);
            Integer maxTokens = checked(request.optionalSmallInteger("maxTokens"), "maxTokens");
            List<String> stop = request.strings("stop");
            Double topP = checked(request.optionalDecimal("topP"), "topP");
            Integer topK = checked(request.optionalSmallInteger("topK"), "topK");
            Long seed = request.optionalInteger("seed").orElse(null);
            ThinkingConfig thinking = request.optionalObject("thinking")
                    .map(config -> inObject(config, budget -> valid(budget, () -> new ThinkingConfig(budget.smallInteger("budgetTokens")))))
                    .orElse(null);
            ResponseFormat format = request.optionalObject("responseFormat").map(InteractionCodec::responseFormat).orElse(ResponseFormat.TEXT);
            return valid(request, () -> new ChatCompletionRequest(model, messages, stream, temperature, tools, toolChoice, thinking,
                    withAddedParameters(new GenerationOptions(maxTokens, stop, topP, topK, seed), request), format));
        });
    }

    private static GenerationOptions withAddedParameters(GenerationOptions options, Fields request) {
        if (!request.reads(PARAMETERS_ADDED_IN)) {
            return options;
        }
        return options
                .withFrequencyPenalty(checked(request.optionalDecimal("frequencyPenalty"), "frequencyPenalty"))
                .withPresencePenalty(checked(request.optionalDecimal("presencePenalty"), "presencePenalty"))
                .withLogitBias(request.optionalObject("logitBias").map(Fields::smallIntegers).orElse(Map.of()))
                .withParallelToolCalls(request.optionalFlag("parallelToolCalls").orElse(null));
    }

    private static <N extends Number> N checked(Optional<N> value, String option) {
        return value.filter(number -> AskedRequest.fits(option, number)).orElse(null);
    }

    /** The options a model took although the gateway's request type refuses them. */
    private static Map<String, Number> uncheckedOptions(Fields request) {
        Map<String, Number> unchecked = new LinkedHashMap<>();
        Stream.of("maxTokens", "topK").forEach(option -> addUnchecked(unchecked, option, request.optionalSmallInteger(option)));
        (request.reads(PARAMETERS_ADDED_IN) ? Stream.of("topP", "frequencyPenalty", "presencePenalty") : Stream.of("topP"))
                .forEach(option -> addUnchecked(unchecked, option, request.optionalDecimal(option)));
        return unchecked;
    }

    private static void addUnchecked(Map<String, Number> unchecked, String option, Optional<? extends Number> value) {
        value.filter(number -> !AskedRequest.fits(option, number)).ifPresent(number -> unchecked.put(option, number));
    }

    private static Set<RequestParameter> ignoredParameters(Fields interaction) {
        if (!interaction.reads(PARAMETERS_ADDED_IN)) {
            return Set.of();
        }
        return interaction.strings("ignoredParameters").stream()
                .map(name -> RequestParameter.named(name).orElseThrow(() -> interaction.mistyped("ignoredParameters",
                        "an array of request parameters, but has " + Json.quote(name))))
                .collect(Collectors.toUnmodifiableSet());
    }

    private static ResponseFormat responseFormat(Fields fields) {
        return inObject(fields, format -> {
            String type = format.string("type");
            return switch (type) {
                case "json_object" -> new ResponseFormat.JsonObject();
                case "json_schema" -> {
                    String name = format.optionalString("name").orElse(null);
                    if (!format.has("schema")) {
                        format.string("schema");
                    }
                    String schema = unembedded(format.raw("schema"));
                    boolean strict = format.optionalFlag("strict").orElse(false);
                    yield valid(format, () -> new ResponseFormat.JsonSchema(name, schema, strict));
                }
                default -> throw format.mistyped("type", "one of json_object, json_schema, but is " + Json.quote(type));
            };
        });
    }

    private static ChatMessage message(Fields message) {
        String role = message.string("role");
        String content = message.string("content");
        List<ToolCall> toolCalls = eachObject(message, "toolCalls", call -> {
            String id = call.optionalString("id").orElse(null);
            String type = call.optionalString("type").orElse(null);
            String name = call.string("name");
            String arguments = call.string("arguments");
            return valid(call, () -> new ToolCall(id, type, name, arguments));
        });
        String toolCallId = message.optionalString("toolCallId").orElse(null);
        CacheControl cacheControl = message.optionalObject("cacheControl")
                .map(control -> inObject(control, marker -> new CacheControl(marker.string("type"), marker.optionalString("ttl").orElse(null))))
                .orElse(null);
        List<ThinkingBlock> thinking = eachObject(message, "thinking", InteractionCodec::thinkingBlock);
        List<Attachment> attachments = eachObject(message, "attachments", part -> {
            String kind = part.string("kind");
            String mediaType = part.optionalString("mediaType").orElse(null);
            String data = part.optionalString("data").orElse(null);
            String url = part.optionalString("url").orElse(null);
            return valid(part, () -> new Attachment(attachmentKind(part, kind), mediaType, data, url));
        });
        return valid(message, () -> new ChatMessage(role, content, toolCalls, toolCallId, cacheControl, thinking, attachments));
    }

    private static Attachment.Kind attachmentKind(Fields part, String written) {
        return Arrays.stream(Attachment.Kind.values())
                .filter(kind -> kind.name().toLowerCase(Locale.ROOT).equals(written))
                .findFirst()
                .orElseThrow(() -> part.mistyped("kind", "one of image, document, but is " + Json.quote(written)));
    }

    private static ThinkingBlock thinkingBlock(Fields block) {
        return new ThinkingBlock(block.string("type"), block.optionalString("thinking").orElse(null),
                block.optionalString("signature").orElse(null), block.optionalString("data").orElse(null));
    }

    private static ProviderResponse chatOutcome(Fields fields) {
        requireOneOutcome(fields, "A chat interaction");
        return fields.optionalObject("response")
                .<ProviderResponse>map(InteractionCodec::completion)
                .orElseGet(() -> error(fields.object("error")));
    }

    private static EmbeddingOutcome embeddingOutcome(Fields fields) {
        requireOneOutcome(fields, "An embedding interaction");
        return fields.optionalObject("response")
                .<EmbeddingOutcome>map(response -> inObject(response, success -> {
                    String model = success.optionalString("model").orElse(null);
                    List<Embedding> data = eachObject(success, "data", InteractionCodec::embedding);
                    int promptTokens = success.smallInteger("promptTokens");
                    return new EmbeddingOutcome.Success(new EmbeddingResponse(model, data, promptTokens),
                            success.optionalString("servedBy").orElse(null), success.optionalString("servedModel").orElse(null),
                            success.optionalSmallInteger("attempts").orElse(1), success.strings("failoverChain"));
                }))
                .orElseGet(() -> new EmbeddingOutcome.Failure(error(fields.object("error"))));
    }

    private static void requireOneOutcome(Fields fields, String what) {
        if (fields.has("response") == fields.has("error")) {
            throw fields.invalid(what + " needs either \"response\" or \"error\"");
        }
    }

    private static Embedding embedding(Fields embedding) {
        int index = embedding.smallInteger("index");
        return new Embedding(index, embedding.numbers("vector").stream().map(Json.Num::floatValue).toList());
    }

    private static ProviderResponse.Completion completion(Fields fields) {
        return inObject(fields, response -> {
            String id = response.optionalString("id").orElse(null);
            String object = response.optionalString("object").orElse(null);
            long created = response.optionalInteger("created").orElse(0L);
            String model = response.optionalString("model").orElse(null);
            List<ChatCompletionChoice> choices = eachObject(response, "choices", choice -> new ChatCompletionChoice(
                    choice.smallInteger("index"),
                    inObject(choice.object("message"), InteractionCodec::message),
                    choice.optionalString("finishReason").orElse(null)));
            Usage usage = response.optionalObject("usage").map(InteractionCodec::usage).orElse(null);
            return new ProviderResponse.Completion(new ChatCompletionResponse(id, object, created, model, choices, usage),
                    response.optionalString("servedBy").orElse(null),
                    response.optionalSmallInteger("attempts").orElse(1),
                    response.strings("failoverChain"));
        });
    }

    private static Usage usage(Fields fields) {
        return inObject(fields, usage -> new Usage(
                usage.smallInteger("promptTokens"), usage.smallInteger("completionTokens"), usage.smallInteger("totalTokens"),
                usage.optionalSmallInteger("cacheWriteTokens").orElse(0),
                usage.optionalSmallInteger("cacheReadTokens").orElse(0)));
    }

    private static ProviderResponse.ProviderError error(Fields fields) {
        return inObject(fields, error -> new ProviderResponse.ProviderError(
                error.string("code"), error.optionalString("message").orElse(null), error.smallInteger("status"), error.flag("retryable"),
                error.optionalSmallInteger("attempts").orElse(1), error.strings("failoverChain")));
    }

    private static RecordedInteraction.Stream stream(String provider, ChatCompletionRequest request, Map<String, Number> uncheckedOptions, Fields fields) {
        List<StreamChunk> chunks = eachObject(fields, "chunks", chunk -> new StreamChunk(
                chunk.optionalString("id").orElse(null),
                chunk.smallInteger("index"),
                chunk.optionalString("content").orElse(null),
                chunk.optionalFlag("last").orElse(false),
                eachObject(chunk, "toolCalls", delta -> new ToolCallDelta(
                        delta.smallInteger("index"), delta.optionalString("id").orElse(null),
                        delta.optionalString("name").orElse(null), delta.optionalString("arguments").orElse(null))),
                chunk.optionalString("finishReason").orElse(null),
                chunk.optionalObject("usage").map(InteractionCodec::usage).orElse(null),
                chunk.optionalObject("thinking").map(block -> inObject(block, InteractionCodec::thinkingBlock)).orElse(null)));
        StreamEnd end = streamEnd(fields);
        List<Duration> delays = fields.numbers("delaysMs").stream().map(delay -> wholeMillis(fields, "delaysMs", delay)).toList();
        return valid(fields, () -> new RecordedInteraction.Stream(provider, request, chunks, end, delays, ignoredParameters(fields), uncheckedOptions));
    }

    private static StreamEnd streamEnd(Fields fields) {
        String end = fields.string("end");
        return switch (end) {
            case "completed" -> new StreamEnd.Completed();
            case "cancelled" -> new StreamEnd.Cancelled();
            case "failed" -> inObject(fields.object("error"), error -> error.has("exception")
                    ? new StreamEnd.OtherFailure(error.string("exception"), error.optionalString("message").orElse(null))
                    : new StreamEnd.ProviderFailure(error.smallInteger("status"), error.string("code"),
                            error.optionalString("message").orElse(null), error.flag("retryable")));
            default -> throw fields.mistyped("end", "one of completed, cancelled, failed, but is " + Json.quote(end));
        };
    }

    private static EmbeddingRequest embeddingRequest(Fields fields) {
        return inObject(fields, request -> {
            String model = request.string("model");
            List<String> inputs = request.strings("inputs");
            Integer dimensions = request.optionalSmallInteger("dimensions").orElse(null);
            return valid(request, () -> new EmbeddingRequest(model, inputs, dimensions));
        });
    }
}
