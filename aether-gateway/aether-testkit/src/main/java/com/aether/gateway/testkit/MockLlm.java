package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ProviderAdapter;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * A scripted, in-process LLM provider. It is a real {@link ProviderAdapter},
 * so the router retries it, fails over from it and opens circuit breakers
 * on it exactly as it does for OpenAI or Anthropic, with no network.
 *
 * <pre>{@code
 * MockLlm primary = MockLlm.named("primary");
 * primary.when(request().lastUserMessageContains("refund")).thenReply("Refund approved");
 * primary.when(anyRequest()).thenFail(Failure.serviceUnavailable()).thenReply("Back again");
 * }</pre>
 *
 * Rules are tried in the order they were scripted and the first match
 * answers. A request that matches no rule throws
 * {@link UnmatchedRequestError}; a mock never invents a default answer.
 * Safe to script and call from several threads.
 */
public final class MockLlm implements ProviderAdapter {

    sealed interface Step permits Step.Answer, Step.Fail {

        String describe();

        record Answer(String describe, Function<ChatCompletionRequest, Reply> reply) implements Step {
        }

        record Fail(Failure failure) implements Step {
            @Override
            public String describe() {
                return "fail with " + failure.describe();
            }
        }
    }

    static final class Rule {
        private final RequestMatcher matcher;
        private final List<Step> steps = new CopyOnWriteArrayList<>();
        private final AtomicInteger served = new AtomicInteger();
        private final Runnable onFirstStep;

        private Rule(RequestMatcher matcher, Runnable onFirstStep) {
            this.matcher = matcher;
            this.onFirstStep = onFirstStep;
        }

        synchronized void add(Step step) {
            steps.add(step);
            if (steps.size() == 1) {
                onFirstStep.run();
            }
        }

        private Step next() {
            return steps.get(Math.min(served.getAndIncrement(), steps.size() - 1));
        }

        private String describe() {
            return "when " + matcher.describe() + " -> " + steps.stream().map(Step::describe).collect(Collectors.joining(", then "));
        }
    }

    private sealed interface EmbeddingScript {

        record Unsupported() implements EmbeddingScript {
        }

        record Vectors(Function<String, List<Float>> vectorOf, Optional<Integer> dimensions) implements EmbeddingScript {
        }

        record Fails(Failure failure) implements EmbeddingScript {
        }
    }

    private final String providerName;
    private final List<Rule> rules = new CopyOnWriteArrayList<>();
    private final List<ChatCompletionRequest> requests = new CopyOnWriteArrayList<>();
    private final List<EmbeddingRequest> embeddingRequests = new CopyOnWriteArrayList<>();
    private final List<UnmatchedRequestError> unmatchedRequests = new CopyOnWriteArrayList<>();
    private final AtomicInteger replies = new AtomicInteger();
    private volatile Streaming defaultStreaming = Streaming.byWord();
    private volatile EmbeddingScript embeddingScript = new EmbeddingScript.Unsupported();
    private volatile Set<RequestParameter> ignored = Set.of();
    private volatile Optional<String> reportedModel = Optional.empty();
    private volatile VirtualClock clock = new VirtualClock();

    private MockLlm(String providerName) {
        this.providerName = providerName;
    }

    /** A mock registered under this provider name, with nothing scripted. */
    public static MockLlm named(String providerName) {
        if (providerName == null || providerName.isBlank()) {
            throw new IllegalArgumentException("a mock provider needs a name");
        }
        return new MockLlm(providerName);
    }

    /** Starts a rule for the requests {@code matcher} accepts; say what happens with {@code then...}. */
    public Stubbing when(RequestMatcher matcher) {
        Rule[] rule = new Rule[1];
        rule[0] = new Rule(matcher, () -> rules.add(rule[0]));
        return new Stubbing(rule[0]);
    }

    /** Answers every request with this text: {@code when(anyRequest()).thenReply(text)}. */
    public MockLlm alwaysReplies(String text) {
        return alwaysReplies(Reply.text(text));
    }

    /** Answers every request with this reply. */
    public MockLlm alwaysReplies(Reply reply) {
        when(RequestMatchers.anyRequest()).thenReply(reply);
        return this;
    }

    /** Fails every request this way: {@code when(anyRequest()).thenFail(failure)}. */
    public MockLlm alwaysFails(Failure failure) {
        when(RequestMatchers.anyRequest()).thenFail(failure);
        return this;
    }

    /** How replies are chunked when streamed, unless a reply says otherwise. One chunk per word by default. */
    public MockLlm streamsAs(Streaming streaming) {
        this.defaultStreaming = streaming;
        return this;
    }

    /**
     * The model name every reply reports, unless a reply sets its own. A
     * real provider often answers with a dated name, such as
     * {@code gpt-5-mini-2025-08-07} for {@code gpt-5-mini}; a mock reports
     * the name it was called with unless told otherwise. Set one to catch
     * code that looks prices up by the reported name instead of
     * {@code servedModel()}.
     */
    public MockLlm reportsModel(String model) {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("a reported model needs a name");
        }
        this.reportedModel = Optional.of(model);
        return this;
    }

    /**
     * Stands for a provider that has no equivalent for these parameters.
     * A gateway reports them as ignored when a request sets them, and
     * passes over this mock when the request is strict. A mock supports
     * every parameter unless told otherwise.
     */
    public MockLlm ignores(RequestParameter... parameters) {
        this.ignored = Set.of(parameters);
        return this;
    }

    /**
     * Supports embeddings, with a vector of this many dimensions derived
     * from each input text: the same text always gets the same vector. A
     * request that states its own {@code dimensions} gets that many.
     */
    public MockLlm embeds(int dimensions) {
        if (dimensions <= 0) {
            throw new IllegalArgumentException("dimensions must be positive, got " + dimensions);
        }
        this.embeddingScript = new EmbeddingScript.Vectors(null, Optional.of(dimensions));
        return this;
    }

    /** Supports embeddings, with the vector this function gives for each input text. */
    public MockLlm embedsWith(Function<String, List<Float>> vectorOf) {
        this.embeddingScript = new EmbeddingScript.Vectors(vectorOf, Optional.empty());
        return this;
    }

    /** Fails every embeddings call this way. */
    public MockLlm embeddingsFail(Failure failure) {
        this.embeddingScript = new EmbeddingScript.Fails(failure);
        return this;
    }

    /** Every chat request received so far, streaming or not, matched or not, oldest first. */
    public List<ChatCompletionRequest> requests() {
        return List.copyOf(requests);
    }

    /** The most recent chat request. Fails if none was received. */
    public ChatCompletionRequest lastRequest() {
        List<ChatCompletionRequest> received = requests();
        if (received.isEmpty()) {
            throw new AssertionError("MockLlm \"" + providerName + "\" has not received any request");
        }
        return received.getLast();
    }

    /** How many chat requests were received. */
    public int callCount() {
        return requests.size();
    }

    /** Every embeddings request received so far, oldest first. */
    public List<EmbeddingRequest> embeddingRequests() {
        return List.copyOf(embeddingRequests);
    }

    /** The errors thrown for requests no rule matched, so a test that swallowed one can still be failed. */
    public List<UnmatchedRequestError> unmatchedRequests() {
        return List.copyOf(unmatchedRequests);
    }

    /** Forgets every rule and all history. */
    public MockLlm reset() {
        rules.clear();
        requests.clear();
        embeddingRequests.clear();
        unmatchedRequests.clear();
        replies.set(0);
        defaultStreaming = Streaming.byWord();
        embeddingScript = new EmbeddingScript.Unsupported();
        ignored = Set.of();
        reportedModel = Optional.empty();
        return this;
    }

    /** The clock simulated latency is spent on. A mock used in an {@link AetherTestGateway} shares the gateway's clock. */
    public VirtualClock clock() {
        return clock;
    }

    void useClock(VirtualClock shared) {
        this.clock = shared;
    }

    @Override
    public String providerName() {
        return providerName;
    }

    @Override
    public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
        return ignored.stream().filter(parameter -> parameter.isAskedForBy(request)).collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public ProviderResponse invoke(ChatCompletionRequest request) {
        requests.add(request);
        return switch (stepFor(request, false)) {
            case Step.Answer answer -> {
                Reply reply = answer.reply().apply(request);
                clock.advance(reply.latency());
                yield new ProviderResponse.Completion(completion(request, reply));
            }
            case Step.Fail fail -> {
                clock.advance(fail.failure().latency());
                yield fail.failure().toProviderError(providerName);
            }
        };
    }

    @Override
    public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
        requests.add(request);
        return switch (stepFor(request, true)) {
            case Step.Answer answer -> streamOf(request, answer.reply().apply(request));
            case Step.Fail fail -> failedStream(fail.failure());
        };
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        embeddingRequests.add(request);
        return switch (embeddingScript) {
            case EmbeddingScript.Unsupported unsupported -> EmbeddingOutcome.unsupportedBy(providerName);
            case EmbeddingScript.Fails fails -> {
                clock.advance(fails.failure().latency());
                yield new EmbeddingOutcome.Failure(fails.failure().toProviderError(providerName));
            }
            case EmbeddingScript.Vectors vectors -> new EmbeddingOutcome.Success(new EmbeddingResponse(
                    request.model(),
                    IntStream.range(0, request.inputs().size())
                            .mapToObj(index -> new Embedding(index, vectorFor(vectors, request, request.inputs().get(index))))
                            .toList(),
                    request.estimatedPromptTokens()));
        };
    }

    private static List<Float> vectorFor(EmbeddingScript.Vectors vectors, EmbeddingRequest request, String text) {
        if (vectors.vectorOf() != null) {
            return vectors.vectorOf().apply(text);
        }
        int dimensions = request.dimensions() != null ? request.dimensions() : vectors.dimensions().orElseThrow();
        SplittableRandom random = new SplittableRandom(text.hashCode());
        return IntStream.range(0, dimensions).mapToObj(index -> (float) (random.nextDouble() * 2 - 1)).toList();
    }

    private Step stepFor(ChatCompletionRequest request, boolean streaming) {
        return rules.stream()
                .filter(rule -> rule.matcher.matches(request))
                .findFirst()
                .map(Rule::next)
                .orElseThrow(() -> unmatched(request, streaming));
    }

    private UnmatchedRequestError unmatched(ChatCompletionRequest request, boolean streaming) {
        UnmatchedRequestError error = new UnmatchedRequestError(unmatchedMessage(request, streaming), providerName, request);
        unmatchedRequests.add(error);
        return error;
    }

    private String unmatchedMessage(ChatCompletionRequest request, boolean streaming) {
        List<String> toolNames = ToolNames.of(request);
        String requestLines = Stream.of(
                        Stream.of("model: " + request.model(), "stream: " + streaming),
                        request.messages().stream().map(message -> message.role() + ": " + Text.quoted(message.content(), 200)),
                        toolNames.isEmpty() ? Stream.<String>empty() : Stream.of("tools: " + String.join(", ", toolNames)))
                .flatMap(Function.identity())
                .map(line -> "  " + line)
                .collect(Collectors.joining("\n"));
        List<Rule> scripted = List.copyOf(rules);
        String ruleLines = scripted.isEmpty()
                ? "  (none)"
                : IntStream.range(0, scripted.size())
                        .mapToObj(index -> "  " + (index + 1) + ". " + scripted.get(index).describe())
                        .collect(Collectors.joining("\n"));
        String advice = scripted.isEmpty()
                ? "Script one first: alwaysReplies(...) or when(...).thenReply(...)"
                : "Add a rule that matches this request, or a catch-all: when(anyRequest()).thenReply(...)";
        return "MockLlm \"" + providerName + "\" received a " + (streaming ? "streaming chat" : "chat")
                + " request that no scripted rule matches.\n\n"
                + "Request:\n" + requestLines + "\n\n"
                + "Scripted rules, in order:\n" + ruleLines + "\n\n"
                + advice;
    }

    private String nextReplyId() {
        return "mock-" + providerName + "-" + replies.incrementAndGet();
    }

    private ChatCompletionResponse completion(ChatCompletionRequest request, Reply reply) {
        return new ChatCompletionResponse(
                nextReplyId(),
                "chat.completion",
                clock.instant().getEpochSecond(),
                reply.model().or(() -> reportedModel).orElse(request.model()),
                List.of(new ChatCompletionChoice(
                        0, new ChatMessage("assistant", reply.text(), reply.toolCalls(), null), reply.finishReasonOrDefault())),
                usageOf(request, reply));
    }

    private static Usage usageOf(ChatCompletionRequest request, Reply reply) {
        return reply.usage().orElseGet(() -> Usage.of(
                request.messages().stream().mapToInt(message -> estimatedTokens(message.content())).sum(),
                estimatedTokens(reply.text())));
    }

    private static int estimatedTokens(String text) {
        return Math.max(1, text.length() / 4);
    }

    private Flow.Publisher<StreamChunk> failedStream(Failure failure) {
        return new ScriptedStream(clock, List.of(), Duration.ZERO, Duration.ZERO,
                Optional.of(() -> failure.toStreamFailure(providerName)), failure.latency());
    }

    private Flow.Publisher<StreamChunk> streamOf(ChatCompletionRequest request, Reply reply) {
        Streaming streaming = reply.streaming().orElse(defaultStreaming);
        Optional<Failure> failure = streaming.failure();
        if (failure.isPresent() && streaming.failAfterChunks() == 0) {
            return failedStream(failure.get());
        }
        List<StreamChunk> whole = chunksOf(nextReplyId(), request, reply, streaming);
        if (failure.isEmpty()) {
            return new ScriptedStream(clock, whole, reply.latency(), streaming.delayBetweenChunks(), Optional.empty(), Duration.ZERO);
        }
        List<StreamChunk> delivered = whole.stream()
                .limit(streaming.failAfterChunks())
                .map(chunk -> new StreamChunk(chunk.id(), chunk.index(), chunk.deltaContent(), false, chunk.toolCallDeltas(), null))
                .toList();
        Supplier<RuntimeException> breaksWith = () -> failure.get().toMidStreamFailure(providerName);
        return new ScriptedStream(clock, delivered, reply.latency(), streaming.delayBetweenChunks(),
                Optional.of(breaksWith), failure.get().latency());
    }

    private static List<StreamChunk> chunksOf(String id, ChatCompletionRequest request, Reply reply, Streaming streaming) {
        List<String> textParts = streaming.split(reply.text());
        List<ToolCall> toolCalls = reply.toolCalls();
        boolean endsWithText = toolCalls.isEmpty() && !textParts.isEmpty();
        String finishReason = reply.finishReasonOrDefault();
        Usage usage = usageOf(request, reply);

        Stream<StreamChunk> text = IntStream.range(0, textParts.size())
                .mapToObj(index -> endsWithText && index == textParts.size() - 1
                        ? new StreamChunk(id, index, textParts.get(index), true, List.of(), finishReason, usage)
                        : new StreamChunk(id, index, textParts.get(index), false));
        List<ToolCallDelta> deltas = IntStream.range(0, toolCalls.size())
                .mapToObj(index -> streaming.split(index, toolCalls.get(index)))
                .flatMap(List::stream)
                .toList();
        Stream<StreamChunk> tools = IntStream.range(0, deltas.size())
                .mapToObj(index -> new StreamChunk(id, textParts.size() + index, "", false, List.of(deltas.get(index)), null));
        Stream<StreamChunk> closing = endsWithText
                ? Stream.empty()
                : Stream.of(new StreamChunk(id, textParts.size() + deltas.size(), "", true, List.of(), finishReason, usage));
        return Stream.of(text, tools, closing).flatMap(Function.identity()).toList();
    }
}
