package com.aether.gateway.core.domain;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Writes a {@link ChatCompletionRequest} one named setting at a time.
 *
 * <pre>{@code
 * ChatCompletionRequest request = ChatCompletionRequest.builder("smart")
 *         .system("Answer briefly.")
 *         .user("Where is my order A-1001?")
 *         .tool("lookup_order", "Look up an order by its id", """
 *                 {"type": "object", "properties": {"id": {"type": "string"}}, "required": ["id"]}""")
 *         .maxTokens(500)
 *         .build();
 * }</pre>
 *
 * <p>Only a model and one message are needed. Every other setting that is
 * left out is not sent, and the provider's own default applies. A value
 * that is out of range is refused by the method that sets it;
 * {@link #build()} refuses a request with something missing and says what.
 *
 * <p>A builder is immutable: every method returns a new one and leaves
 * this one as it was. It can be kept, shared between threads and used as
 * the start of many requests. Mind that a call whose result is not used
 * has no effect.
 */
public final class ChatCompletionRequestBuilder {

    private static final double MAX_TEMPERATURE = 2;

    /** Carries the settings before the model and the messages are known; those two are replaced by {@link #build()}. */
    private static final ChatCompletionRequest NOTHING_SET =
            new ChatCompletionRequest("not set", List.of(ChatMessage.user("not set")), false);

    private final String model;
    private final List<ChatMessage> messages;
    private final ChatCompletionRequest settings;

    private ChatCompletionRequestBuilder(String model, List<ChatMessage> messages, ChatCompletionRequest settings) {
        this.model = model;
        this.messages = messages;
        this.settings = settings;
    }

    static ChatCompletionRequestBuilder forModel(String model) {
        return new ChatCompletionRequestBuilder(model, List.of(), NOTHING_SET);
    }

    static ChatCompletionRequestBuilder startingWith(ChatCompletionRequest request) {
        return new ChatCompletionRequestBuilder(request.model(), request.messages(), request);
    }

    /** The route alias in routing.yaml, or the model name when the gateway routes by model. */
    public ChatCompletionRequestBuilder model(String model) {
        return new ChatCompletionRequestBuilder(model, messages, settings);
    }

    /** Adds instructions for the model. */
    public ChatCompletionRequestBuilder system(String text) {
        return message(ChatMessage.system(text));
    }

    /** Adds what the user says. */
    public ChatCompletionRequestBuilder user(String text) {
        return message(ChatMessage.user(text));
    }

    /** Adds what the user says, with images or documents. */
    public ChatCompletionRequestBuilder user(String text, Attachment... attachments) {
        return message(ChatMessage.user(text).withAttachments(List.of(attachments)));
    }

    /** Adds an earlier answer of the model. For one that called tools use {@link #toolResults}. */
    public ChatCompletionRequestBuilder assistant(String text) {
        return message(ChatMessage.assistant(text));
    }

    /**
     * Adds an answer that called tools and, after it, the result of each
     * call, which is how the model gets them back.
     *
     * @param answer the model's message, {@code completion.message()}
     * @param runTool runs one call and returns its result, usually JSON. A failure is a result too: say
     *     what went wrong and the model can react to it. It is called here, once for each call, in order
     */
    public ChatCompletionRequestBuilder toolResults(ChatMessage answer, Function<ToolCall, String> runTool) {
        if (answer.toolCalls().isEmpty()) {
            throw new IllegalArgumentException("The answer called no tool, so there are no results to add");
        }
        return messages(Stream.concat(Stream.of(answer),
                answer.toolCalls().stream().map(call -> ChatMessage.toolResult(call, runTool.apply(call)))).toList());
    }

    /**
     * Adds the result of one tool call, for results that are gathered in
     * some other way than {@link #toolResults} does. The answer that asked
     * comes first, with {@link #message}, then one result for every call
     * it made: a provider refuses a call without a result.
     *
     * @param result what the tool returned, usually JSON
     */
    public ChatCompletionRequestBuilder toolResult(ToolCall call, String result) {
        return message(ChatMessage.toolResult(call, result));
    }

    /** Adds a message after those already added. */
    public ChatCompletionRequestBuilder message(ChatMessage message) {
        return messages(List.of(message));
    }

    /** Adds messages, such as the conversation so far, after those already added. */
    public ChatCompletionRequestBuilder messages(List<ChatMessage> more) {
        return new ChatCompletionRequestBuilder(model, Stream.concat(messages.stream(), more.stream()).toList(), settings);
    }

    /**
     * Offers the model a tool, described for every provider alike.
     *
     * @param name what the model calls it by
     * @param description what it does and when to use it; null for none
     * @param parametersSchemaJson a JSON Schema object for its arguments, as JSON text; {@code {"type": "object"}}
     *     for a tool that takes none
     */
    public ChatCompletionRequestBuilder tool(String name, String description, String parametersSchemaJson) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("A tool must have a name");
        }
        if (!JsonText.isObject(parametersSchemaJson)) {
            throw new IllegalArgumentException(
                    "The parameters of tool '" + name + "' must be a JSON Schema object (got: " + parametersSchemaJson + ")");
        }
        String describedAs = description == null ? "" : ",\"description\":" + JsonText.quoted(description);
        return tool("{\"type\":\"function\",\"function\":{\"name\":" + JsonText.quoted(name) + describedAs
                + ",\"parameters\":" + parametersSchemaJson.strip() + "}}");
    }

    /** Offers the model a tool whose definition is already written in the chat completions format. */
    public ChatCompletionRequestBuilder tool(String definitionJson) {
        if (!JsonText.isObject(definitionJson)) {
            throw new IllegalArgumentException(
                    "A tool definition must be a JSON object in the chat completions format (got: " + definitionJson + ")");
        }
        return with(request -> request.withTools(Stream.concat(request.tools().stream(), Stream.of(definitionJson)).toList()));
    }

    /** Whether the model may, must or must not call a tool. Left out, the model decides. */
    public ChatCompletionRequestBuilder toolChoice(ToolChoice choice) {
        return with(request -> request.withToolChoice(choice.json()));
    }

    /** The form of the answer: text, any JSON object, or JSON that follows a schema. */
    public ChatCompletionRequestBuilder responseFormat(ResponseFormat format) {
        return with(request -> request.withResponseFormat(format));
    }

    /** From 0, the most predictable, to 2. */
    public ChatCompletionRequestBuilder temperature(double temperature) {
        if (!(temperature >= 0 && temperature <= MAX_TEMPERATURE)) {
            throw new IllegalArgumentException("temperature must be between 0 and 2 (got " + temperature + ")");
        }
        return with(request -> request.withTemperature(temperature));
    }

    /** The most tokens the answer may have. */
    public ChatCompletionRequestBuilder maxTokens(int maxTokens) {
        return withOption(options -> options.withMaxTokens(maxTokens));
    }

    /** From 0 to 1: only the most likely tokens that together have this probability are considered. */
    public ChatCompletionRequestBuilder topP(double topP) {
        return withOption(options -> options.withTopP(topP));
    }

    /** Only this many of the most likely tokens are considered. */
    public ChatCompletionRequestBuilder topK(int topK) {
        return withOption(options -> options.withTopK(topK));
    }

    /** Asks for the same answer to the same request, as far as the provider can. */
    public ChatCompletionRequestBuilder seed(long seed) {
        return withOption(options -> options.withSeed(seed));
    }

    /** Texts the answer ends before. Replaces those set earlier. */
    public ChatCompletionRequestBuilder stop(String... sequences) {
        return withOption(options -> options.withStop(List.of(sequences)));
    }

    /** From -2 to 2; positive values make the model repeat itself less. */
    public ChatCompletionRequestBuilder frequencyPenalty(double penalty) {
        return withOption(options -> options.withFrequencyPenalty(penalty));
    }

    /** From -2 to 2; positive values make the model move to new topics. */
    public ChatCompletionRequestBuilder presencePenalty(double penalty) {
        return withOption(options -> options.withPresencePenalty(penalty));
    }

    /** A bias from -100 to 100 for each token id of the provider's own tokenizer. */
    public ChatCompletionRequestBuilder logitBias(Map<String, Integer> biasByToken) {
        return withOption(options -> options.withLogitBias(biasByToken));
    }

    /** False asks for at most one tool call in an answer. */
    public ChatCompletionRequestBuilder parallelToolCalls(boolean allowed) {
        return withOption(options -> options.withParallelToolCalls(allowed));
    }

    /**
     * Refuses the request when no provider on its route applies every
     * parameter as asked. Without it, a parameter that the provider which
     * answers has no equivalent for is left out, and the answer's
     * {@code ignoredParameters()} names it.
     */
    public ChatCompletionRequestBuilder strictParameters() {
        return withOption(options -> options.withStrict(true));
    }

    /** Takes these options in place of all that were set before: every setting from {@link #maxTokens} to {@link #strictParameters}. */
    public ChatCompletionRequestBuilder options(GenerationOptions options) {
        return with(request -> request.withOptions(options));
    }

    /** How long a reasoning model may think first: {@code low}, {@code medium}, {@code high}, or {@code none} for not at all. */
    public ChatCompletionRequestBuilder reasoningEffort(String effort) {
        ThinkingConfig thinking = ThinkingConfig.fromReasoningEffort(effort).orElse(null);
        return with(request -> request.withThinking(thinking));
    }

    /** The most tokens a reasoning model may spend on thinking, at least {@value ThinkingConfig#MIN_BUDGET_TOKENS}. */
    public ChatCompletionRequestBuilder reasoningBudget(int tokens) {
        return with(request -> request.withThinking(new ThinkingConfig(tokens)));
    }

    /**
     * Marks the request as one whose answer is streamed. The use case it
     * is given to decides how it is answered; the mark lets logs,
     * observers and recorded tests tell the two apart.
     */
    public ChatCompletionRequestBuilder streamed() {
        return with(request -> request.withStream(true));
    }

    /** The end customer and product feature the cost of this request is attributed to. */
    public ChatCompletionRequestBuilder attribution(RequestAttribution attribution) {
        return with(request -> request.withAttribution(attribution));
    }

    /**
     * The request.
     *
     * @throws IllegalStateException when the model or the messages are missing, a tool choice was set and
     *     no tool, two tools have the same name, or a tool result answers no call of an earlier message;
     *     the message names everything that is wrong
     */
    public ChatCompletionRequest build() {
        List<String> problems = Stream.of(missingModel(), missingMessages(), toolChoiceWithoutTools(), toolsOfTheSameName(), resultsWithoutACall())
                .flatMap(problem -> problem).toList();
        if (!problems.isEmpty()) {
            throw new IllegalStateException(String.join(". ", problems));
        }
        return settings.withModel(model).withMessages(messages);
    }

    private Stream<String> missingModel() {
        return hasModel()
                ? Stream.empty()
                : Stream.of("The request has no model. Name a route alias from routing.yaml: ChatCompletionRequest.builder(\"smart\")");
    }

    private Stream<String> missingMessages() {
        return messages.isEmpty()
                ? Stream.of("The request" + (hasModel() ? " for model '" + model + "'" : "")
                        + " has no messages. Add at least one, for example user(\"...\")")
                : Stream.empty();
    }

    private Stream<String> toolChoiceWithoutTools() {
        return settings.toolChoice() != null && settings.tools().isEmpty()
                ? Stream.of("The request has a tool choice but no tools. Add one with tool(...) or leave the choice out")
                : Stream.empty();
    }

    private Stream<String> toolsOfTheSameName() {
        List<String> names = settings.tools().stream().flatMap(definition -> toolName(definition).stream()).toList();
        return names.stream().distinct().filter(name -> Collections.frequency(names, name) > 1)
                .map(name -> "The request offers more than one tool named '" + name + "'. A model calls a tool by its name, so each needs its own");
    }

    /** A tool of the provider's own, such as a web search, is no function and has no name here. */
    private static Optional<String> toolName(String definitionJson) {
        return JsonText.parse(definitionJson)
                .flatMap(definition -> definition instanceof Map<?, ?> tool ? Optional.ofNullable(tool.get("function")) : Optional.empty())
                .flatMap(function -> function instanceof Map<?, ?> described ? Optional.ofNullable(described.get("name")) : Optional.empty())
                .map(String::valueOf);
    }

    private Stream<String> resultsWithoutACall() {
        return IntStream.range(0, messages.size())
                .filter(at -> messages.get(at).toolCallId() != null && !isCalledBefore(at, messages.get(at).toolCallId()))
                .mapToObj(at -> "The request has a result for the tool call '" + messages.get(at).toolCallId() + "' but no earlier message made that"
                        + " call. Add the answer that did first, or both at once with toolResults(...)");
    }

    private boolean isCalledBefore(int position, String callId) {
        return messages.subList(0, position).stream().flatMap(message -> message.toolCalls().stream()).anyMatch(call -> callId.equals(call.id()));
    }

    private boolean hasModel() {
        return model != null && !model.isBlank();
    }

    private ChatCompletionRequestBuilder with(UnaryOperator<ChatCompletionRequest> setting) {
        return new ChatCompletionRequestBuilder(model, messages, setting.apply(settings));
    }

    private ChatCompletionRequestBuilder withOption(UnaryOperator<GenerationOptions> option) {
        return with(request -> request.withOptions(option.apply(request.options())));
    }
}
