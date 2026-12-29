package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Operation;
import com.aether.gateway.testkit.SimulatedProvider;
import com.aether.gateway.testkit.VirtualClock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * One test's use of one cassette. In replay (the default) it answers
 * requests from the cassette and never calls a provider; a request the
 * cassette did not record fails with a {@link CassetteMismatchError}.
 * When recording it passes requests to the live source, keeps what came
 * back, and writes the cassette when it is closed.
 *
 * <pre>{@code
 * try (CassetteSession session = CassetteSession.builder()
 *         .store(CassetteStore.directory(Path.of("src/test/resources/aether-cassettes")))
 *         .name("RefundAssistantTest/answersARefundQuestion")
 *         .mode(RecordingEnvironment.system().mode(CassetteMode.REPLAY))
 *         .open()) {
 *     AetherTestGateway gateway = AetherTestGateway.of(session.provider(openAiAdapter));
 *     gateway.chat("gpt-4o", "Can I get a refund?");
 * }
 * }</pre>
 *
 * {@link #provider} gives a provider adapter for a test gateway.
 * {@link #chat}, {@link #stream} and {@link #embed} are the same thing
 * one level down, for recording around something that is not a provider
 * adapter: the caller supplies the request in the gateway's types and a
 * function that performs the live call.
 *
 * <p>A session is thread-safe and belongs to one test. Open one per test.
 */
public final class CassetteSession implements AutoCloseable {

    private static final String HOW_TO_RECORD = "-D" + RecordingEnvironment.MODE_PROPERTY + "=record or " + RecordingEnvironment.MODE_VARIABLE + "=record";

    private static final Pattern NUMBERS_OF_INVOCATIONS = Pattern.compile("(-\\d+)+$");

    private static final class Recording {
        private final int number;
        private final RecordedInteraction interaction;
        private final Map<String, Object> view;
        private boolean used;

        private Recording(int number, RecordedInteraction interaction, Map<String, Object> view) {
            this.number = number;
            this.interaction = interaction;
            this.view = view;
        }
    }

    private record Candidate(Recording recording, List<RequestDiff.Difference> differences, boolean accepted) {

        /** How far the prompt is from the recorded one. It ranks before the number of differing fields, so a reworded question with another temperature is closer than a different question. */
        double promptDistance() {
            return differences.stream().filter(RequestDiff.Difference::inPrompt).mapToDouble(RequestDiff.Difference::distance).sum();
        }
    }

    private final String name;
    private final CassetteStore store;
    private final MatchRules rules;
    private final Redaction redaction;
    private final boolean recording;
    private final Optional<VirtualClock> replayClock;
    private final Optional<LongSupplier> timer;
    private final List<Recording> recordings;
    private final Map<Integer, RecordedInteraction> recorded = new TreeMap<>();
    private final Set<String> maskedSettings = new TreeSet<>();
    private final List<CassetteMismatchError> mismatches = new CopyOnWriteArrayList<>();
    private final Set<String> simulatedProviders = ConcurrentHashMap.newKeySet();
    private final List<String> refusals = new CopyOnWriteArrayList<>();
    private final List<AssertionError> unknownAnswers = new CopyOnWriteArrayList<>();
    private final LiveReplies replies;
    private final boolean answersAsReplayed;
    private int reserved;
    private boolean closed;

    private CassetteSession(Builder builder, boolean recording, Cassette cassette) {
        this.name = builder.name;
        this.store = builder.store;
        this.rules = builder.rules;
        this.redaction = builder.redaction;
        this.replies = new LiveReplies(builder.redaction);
        this.recording = recording;
        this.answersAsReplayed = builder.answersAsReplayed;
        this.replayClock = Optional.ofNullable(builder.replayClock);
        this.timer = Optional.ofNullable(builder.timer);
        this.maskedSettings.addAll(cassette.maskedSettings());
        List<RecordedInteraction> interactions = cassette.interactions();
        this.recordings = IntStream.range(0, interactions.size())
                .mapToObj(index -> new Recording(index + 1, interactions.get(index), rules.view(redaction.withoutExcluded(requestOf(interactions.get(index))))))
                .toList();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** The cassette's name in its store. */
    public String name() {
        return name;
    }

    /**
     * Where the cassette is: the file or classpath resource it was read
     * from, or the absolute path of the file a recording is written to.
     */
    public String location() {
        return store.locate(name);
    }

    /** True when this session calls live providers and will write the cassette; false when it replays. */
    public boolean recording() {
        return recording;
    }

    /**
     * A provider for a test gateway that stands in for this adapter and
     * carries its name. Replay never invokes the adapter; recording
     * invokes it for every call.
     */
    public CassetteLlm provider(ProviderAdapter live) {
        Objects.requireNonNull(live, "live");
        if (live instanceof MockLlm || live instanceof SimulatedProvider provider && provider.simulated()) {
            simulatedProviders.add(live.providerName());
        }
        return new CassetteLlm(this, live.providerName(), Optional.of(live));
    }

    /** A replay-only provider of this name, for a test that has no live adapter at hand. It cannot record. */
    public CassetteLlm provider(String providerName) {
        Objects.requireNonNull(providerName, "providerName");
        if (recording) {
            throw new IllegalStateException("Cassette \"" + name + "\" is being recorded, and provider \"" + providerName
                    + "\" has no live adapter to record from. Create it with provider(ProviderAdapter) instead.");
        }
        return new CassetteLlm(this, providerName, Optional.empty());
    }

    /**
     * Answers a chat request: from the cassette in replay, without
     * calling {@code live}; from {@code live} when recording, keeping the
     * exchange. {@code provider} names the source and is stored with the
     * recording.
     */
    public ProviderResponse chat(String provider, ChatCompletionRequest request, Supplier<ProviderResponse> live) {
        return chat(provider, AskedRequest.of(request), live, Set::of);
    }

    /**
     * As {@link #chat(String, ChatCompletionRequest, Supplier)}, for a
     * model that is asked with options {@code request} cannot hold because
     * the gateway refuses them, such as a {@code maxTokens} of -1. They are
     * recorded and compared as they are. The options are {@code maxTokens},
     * {@code topP}, {@code topK}, {@code frequencyPenalty} and
     * {@code presencePenalty}; one given here replaces the request's own.
     */
    public ProviderResponse chat(String provider, ChatCompletionRequest request, Map<String, Number> options, Supplier<ProviderResponse> live) {
        return chat(provider, AskedRequest.of(request, options), live, Set::of);
    }

    ProviderResponse chat(String provider, AskedRequest asked, Supplier<ProviderResponse> live, Supplier<Set<RequestParameter>> ignored) {
        if (!recording) {
            RecordedInteraction.Chat hit = (RecordedInteraction.Chat) answerFor(
                    Operation.CHAT, provider, InteractionCodec.request(asked), asked.request());
            spend(hit.latency());
            return hit.response();
        }
        int slot = reserve();
        long startedAt = now();
        ProviderResponse response = live.get();
        if (response instanceof ProviderResponse.ProviderError error) {
            noteRefusal(provider, error.httpStatus(), error.errorCode());
        }
        RecordedInteraction.Chat stored = (RecordedInteraction.Chat) file(slot, new RecordedInteraction.Chat(
                provider, asked.request(), response, since(startedAt), ignored.get(), asked.uncheckedOptions()));
        if (!answersAsReplayed) {
            return response;
        }
        replies.remember(response, stored.response());
        return AsReplayed.answer(response, stored.response());
    }

    /** The streaming counterpart of {@link #chat}. In replay a request with no recording fails here, before anything is subscribed. */
    public Flow.Publisher<StreamChunk> stream(String provider, ChatCompletionRequest request, Supplier<Flow.Publisher<StreamChunk>> live) {
        return stream(provider, AskedRequest.of(request), live, Set::of);
    }

    /** As {@link #stream(String, ChatCompletionRequest, Supplier)}, with options as in {@link #chat(String, ChatCompletionRequest, Map, Supplier)}. */
    public Flow.Publisher<StreamChunk> stream(
            String provider, ChatCompletionRequest request, Map<String, Number> options, Supplier<Flow.Publisher<StreamChunk>> live) {
        return stream(provider, AskedRequest.of(request, options), live, Set::of);
    }

    Flow.Publisher<StreamChunk> stream(
            String provider, AskedRequest asked, Supplier<Flow.Publisher<StreamChunk>> live, Supplier<Set<RequestParameter>> ignored) {
        if (!recording) {
            RecordedInteraction.Stream hit = (RecordedInteraction.Stream) answerFor(
                    Operation.STREAM, provider, InteractionCodec.request(asked), asked.request());
            return new ReplayedStream(hit, replayClock);
        }
        int slot = reserve();
        long startedAt = now();
        Flow.Publisher<StreamChunk> upstream = live.get();
        return subscriber -> upstream.subscribe(new RecordingSubscriber(
                answersAsReplayed ? new HeldBack(subscriber, slot) : subscriber, slot, provider, asked, startedAt, ignored.get()));
    }

    /** What the provider ignored when the answer this request would get next was recorded; nothing when there is none. */
    synchronized Set<RequestParameter> ignoredParameters(String provider, ChatCompletionRequest request) {
        Operation operation = request.stream() ? Operation.STREAM : Operation.CHAT;
        return candidates(operation, provider, InteractionCodec.request(AskedRequest.of(request)), request).stream()
                .filter(Candidate::accepted)
                .map(Candidate::recording)
                .filter(held -> !held.used)
                .findFirst()
                .map(held -> switch (held.interaction) {
                    case RecordedInteraction.Chat chat -> chat.ignoredParameters();
                    case RecordedInteraction.Stream stream -> stream.ignoredParameters();
                    case RecordedInteraction.Embedding embedding -> Set.<RequestParameter>of();
                })
                .orElse(Set.of());
    }

    /** The embeddings counterpart of {@link #chat}. */
    public EmbeddingOutcome embed(String provider, EmbeddingRequest request, Supplier<EmbeddingOutcome> live) {
        if (!recording) {
            RecordedInteraction.Embedding hit = (RecordedInteraction.Embedding) answerFor(Operation.EMBEDDING, provider, InteractionCodec.request(request), null);
            spend(hit.latency());
            return hit.outcome();
        }
        int slot = reserve();
        long startedAt = now();
        EmbeddingOutcome outcome = live.get();
        if (outcome instanceof EmbeddingOutcome.Failure failure) {
            noteRefusal(provider, failure.error().httpStatus(), failure.error().errorCode());
        }
        RecordedInteraction.Embedding stored = (RecordedInteraction.Embedding) file(
                slot, new RecordedInteraction.Embedding(provider, request, outcome, since(startedAt)));
        return answersAsReplayed ? AsReplayed.outcome(outcome, stored.outcome()) : outcome;
    }

    /**
     * The request to send to the live provider for one the application
     * built from masked answers: what the provider itself said is put back
     * as it said it. If that is not certain the request fails, and with it
     * the recording, also when the application catches the error.
     */
    ChatCompletionRequest asTheProviderKnowsIt(ChatCompletionRequest request) {
        try {
            return replies.restoredIn(request);
        } catch (AssertionError unknown) {
            unknownAnswers.add(unknown);
            throw unknown;
        }
    }

    private void noteRefusal(String provider, int status, String code) {
        if (simulatedProviders.contains(provider)) {
            return;
        }
        if (status == 401 || status == 403 || UpstreamFailure.AUTH_FAILED.equals(code)) {
            refusals.add("provider \"" + provider + "\" refused the key or denied access (status " + status + ").\n"
                    + "Such an answer often repeats part of the key, and a recording of it would not test the application. "
                    + "Set a key the provider accepts and record again.");
        }
    }

    /** In replay, every interaction the cassette holds; when recording, those recorded so far, in the order they began. */
    public synchronized List<RecordedInteraction> interactions() {
        return recording ? List.copyOf(recorded.values()) : recordings.stream().map(held -> held.interaction).toList();
    }

    /** The interactions of the cassette that no request has been answered with yet. Empty when recording. */
    public synchronized List<RecordedInteraction> unusedInteractions() {
        return recordings.stream().filter(held -> !held.used).map(held -> held.interaction).toList();
    }

    /** Fails if the cassette holds an interaction this session never replayed. */
    public synchronized void verifyAllInteractionsUsed() {
        List<Recording> unused = recordings.stream().filter(held -> !held.used).toList();
        if (!unused.isEmpty()) {
            throw new AssertionError("Cassette \"" + name + "\" holds " + counted(unused.size(), "interaction") + " this test never replayed:\n"
                    + unused.stream().map(this::summary).collect(Collectors.joining("\n"))
                    + "\nRecord the cassette again to drop them, or remove them from the file.");
        }
    }

    /** Every mismatch this session has thrown, so a test that swallowed one can still be failed. */
    public List<CassetteMismatchError> mismatches() {
        return List.copyOf(mismatches);
    }

    /** This failure as a test may show it: see {@link Redaction#withoutSecrets}, with the redaction of this session. */
    public Throwable withoutSecrets(Throwable failure) {
        return redaction.withoutSecrets(failure);
    }

    /**
     * The placeholders in this text that the redaction of this session can
     * have put there: of the kinds of value it masks, and {@code [REDACTED]}
     * if it leaves a field of an answer out.
     */
    public List<String> placeholdersIn(String text) {
        return redaction.placeholdersIn(text);
    }

    /**
     * When recording, writes the cassette; in replay, does nothing. Nothing
     * is written, and this fails with a {@link CassetteSecretException},
     * when a provider refused its key during the recording or masking could
     * not remove a secret; or with an {@link AssertionError} when a request
     * could not be sent with the provider's own earlier answers. Closing
     * twice is harmless.
     */
    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (!recording) {
            return;
        }
        if (!refusals.isEmpty()) {
            throw new CassetteSecretException("Cassette \"" + name + "\" was not written: " + refusals.get(0));
        }
        if (!unknownAnswers.isEmpty()) {
            throw new AssertionError("Cassette \"" + name + "\" was not written. " + unknownAnswers.getFirst().getMessage(), unknownAnswers.getFirst());
        }
        String json = new Cassette(List.copyOf(recorded.values()), List.copyOf(maskedSettings)).toJson();
        List<String> leaks = redaction.leaksIn(json);
        if (!leaks.isEmpty()) {
            throw new CassetteSecretException("Cassette \"" + name + "\" was not written: it would contain a secret that masking could not remove.\n"
                    + leaks.stream().map(leak -> "  " + leak).collect(Collectors.joining("\n"))
                    + "\nMasking rewrites text values. A secret in a name, such as that of a field, a tool or a model, or in a number stays where it is, so the recording is refused. "
                    + "Take the secret out of the request, or leave the field out with Redaction.excludeFields(...).");
        }
        store.write(name, json);
    }

    /** Ends the session without writing anything, for a recording that should not be kept, such as one from a failed test. */
    public synchronized void discard() {
        closed = true;
    }

    private synchronized RecordedInteraction answerFor(Operation operation, String provider, Map<String, Object> request, ChatCompletionRequest chat) {
        List<Candidate> candidates = candidates(operation, provider, request, chat);
        List<Candidate> matches = candidates.stream().filter(Candidate::accepted).toList();
        Optional<Candidate> next = matches.stream().filter(match -> !match.recording().used).findFirst();
        if (next.isPresent()) {
            next.get().recording().used = true;
            return next.get().recording().interaction;
        }
        CassetteMismatchError mismatch = new CassetteMismatchError(mismatchMessage(
                operation, provider, candidates, matches, redaction.maskedRequest(request).settings()), name, provider);
        mismatches.add(mismatch);
        throw mismatch;
    }

    private List<Candidate> candidates(Operation operation, String provider, Map<String, Object> request, ChatCompletionRequest chat) {
        Map<String, Object> masked = redaction.masked(request);
        Map<String, Object> received = rules.view(masked);
        ChatCompletionRequest maskedChat = chat == null ? null : InteractionCodec.chatRequest(masked, chat.stream());
        return recordings.stream()
                .filter(held -> held.interaction.operation() == operation)
                .map(held -> candidate(held, provider, received, maskedChat))
                .toList();
    }

    private Candidate candidate(Recording held, String provider, Map<String, Object> received, ChatCompletionRequest chat) {
        List<RequestDiff.Difference> differences = new ArrayList<>();
        boolean sameProvider = !rules.comparesProvider() || held.interaction.provider().equals(provider);
        if (!sameProvider) {
            differences.add(RequestDiff.of("provider", held.interaction.provider(), provider));
        }
        differences.addAll(RequestDiff.between(held.view, received));
        boolean accepted = chat != null && rules.custom().isPresent()
                ? sameProvider && rules.custom().get().test(chatRequestOf(held.interaction), chat)
                : differences.isEmpty();
        return new Candidate(held, differences, accepted);
    }

    private String mismatchMessage(Operation operation, String provider, List<Candidate> candidates, List<Candidate> matches,
                                   Set<String> maskedHere) {
        String what = "this " + InteractionCodec.name(operation) + " request to provider \"" + provider + "\"";
        String footer = "\n\nThe cassette holds " + counted(recordings.size(), "interaction") + ", "
                + recordings.stream().filter(held -> held.used).count() + " of them replayed so far. Replay never calls a provider:\n"
                + "if the request changed on purpose, record the cassette again with " + HOW_TO_RECORD + ".";
        if (!matches.isEmpty()) {
            return "Cassette \"" + name + "\" has no unused recording left for " + what + ".\n\n"
                    + "It was recorded " + counted(matches.size(), "time") + " (" + (matches.size() == 1 ? "interaction " : "interactions ")
                    + matches.stream().map(match -> "#" + match.recording().number).collect(Collectors.joining(", "))
                    + ") and this is request number " + (matches.size() + 1) + "." + footer;
        }
        String header = "No recorded interaction in cassette \"" + name + "\" matches " + what + ".\n\n";
        Optional<Candidate> closest = candidates.stream().min(Comparator
                .comparingDouble(Candidate::promptDistance)
                .thenComparingInt(candidate -> candidate.differences().size())
                .thenComparing(candidate -> candidate.recording().used)
                .thenComparingInt(candidate -> candidate.recording().number));
        if (closest.isEmpty()) {
            return header + "It holds no " + InteractionCodec.name(operation) + " interaction at all." + footer;
        }
        List<RequestDiff.Difference> differences = closest.get().differences();
        String rejected = rules.custom().isPresent() && operation != Operation.EMBEDDING ? "which the custom matcher rejected and " : "";
        String closestIs = "Closest is interaction #" + closest.get().recording().number + ", " + rejected;
        String described = RequestDiff.describe(differences, redaction.inOneMessage());
        return header + (differences.isEmpty()
                ? closestIs + "whose fields are the same."
                : closestIs + "which differs in " + counted(differences.size(), "field") + ":\n" + described) + maskedIn(described, maskedHere) + footer;
    }

    /** Settings differ between machines, and with them what is masked. */
    private String maskedIn(String differences, Set<String> maskedHere) {
        if (!differences.contains(Redaction.SECRET_PLACEHOLDER) || maskedSettings.isEmpty() && maskedHere.isEmpty()) {
            return "";
        }
        return "\n\nWhile recording, the values of these settings were masked as secrets: " + listed(maskedSettings) + ". In this run: " + listed(maskedHere)
                + ".\nA setting whose value is no secret can be taken out: in a Spring test with @AetherCassette(notSecret = \"...\"). Then record the cassette again.";
    }

    private static String listed(Set<String> settings) {
        return settings.isEmpty() ? "none" : String.join(", ", settings);
    }

    private synchronized int reserve() {
        if (closed) {
            throw new IllegalStateException("The session for cassette \"" + name + "\" is closed; a request arrived after its test ended.");
        }
        return ++reserved;
    }

    private RecordedInteraction file(int slot, RecordedInteraction interaction) {
        Map<String, Object> json = InteractionCodec.encode(interaction);
        Set<String> settings = maskedOrRefused(json);
        RecordedInteraction stored = InteractionCodec.decode(json, "interaction");
        synchronized (this) {
            recorded.put(slot, stored);
            maskedSettings.addAll(settings);
        }
        return stored;
    }

    private Set<String> maskedOrRefused(Map<String, Object> interaction) {
        try {
            return redaction.mask(interaction);
        } catch (CassetteSecretException unmaskable) {
            refusals.add(unmaskable.getMessage());
            throw unmaskable;
        }
    }

    private void spend(Duration latency) {
        replayClock.ifPresent(clock -> clock.advance(latency));
    }

    private long now() {
        return timer.map(LongSupplier::getAsLong).orElse(0L);
    }

    private Duration since(long startedAt) {
        return Duration.ofMillis((now() - startedAt) / 1_000_000);
    }

    private static Map<String, Object> requestOf(RecordedInteraction interaction) {
        return switch (interaction) {
            case RecordedInteraction.Chat chat -> InteractionCodec.request(new AskedRequest(chat.request(), chat.uncheckedOptions()));
            case RecordedInteraction.Stream stream -> InteractionCodec.request(new AskedRequest(stream.request(), stream.uncheckedOptions()));
            case RecordedInteraction.Embedding embedding -> InteractionCodec.request(embedding.request());
        };
    }

    private static ChatCompletionRequest chatRequestOf(RecordedInteraction interaction) {
        return switch (interaction) {
            case RecordedInteraction.Chat chat -> chat.request();
            case RecordedInteraction.Stream stream -> stream.request();
            case RecordedInteraction.Embedding embedding -> throw new IllegalStateException("an embedding has no chat request");
        };
    }

    private String summary(Recording held) {
        String request = switch (held.interaction) {
            case RecordedInteraction.Embedding embedding -> counted(embedding.request().inputs().size(), "input");
            default -> {
                List<ChatMessage> messages = chatRequestOf(held.interaction).messages();
                ChatMessage last = messages.get(messages.size() - 1);
                yield last.role() + " " + quoted(redaction.inOneMessage().apply(last.content()));
            }
        };
        return "  #" + held.number + " " + InteractionCodec.name(held.interaction.operation()) + " to \"" + held.interaction.provider() + "\": " + request;
    }

    private static String quoted(String text) {
        return "\"" + (text.length() <= 60 ? text : text.substring(0, 60) + "...") + "\"";
    }

    private static String counted(long count, String noun) {
        return count + " " + noun + (count == 1 ? "" : "s");
    }

    /** Passes a live stream through while keeping its chunks, and files the exchange when the stream ends. */
    private final class RecordingSubscriber implements Flow.Subscriber<StreamChunk> {
        private final Flow.Subscriber<? super StreamChunk> downstream;
        private final int slot;
        private final String provider;
        private final AskedRequest asked;
        private final Set<RequestParameter> ignored;
        private final List<StreamChunk> chunks = new CopyOnWriteArrayList<>();
        private final List<Duration> delays = new CopyOnWriteArrayList<>();
        private final AtomicLong lastEventAt;
        private final AtomicBoolean filed = new AtomicBoolean();
        private final boolean heldBack;
        private volatile CassetteSecretException unfiled;

        private RecordingSubscriber(Flow.Subscriber<? super StreamChunk> downstream, int slot, String provider, AskedRequest asked,
                                    long startedAt, Set<RequestParameter> ignored) {
            this.downstream = downstream;
            this.heldBack = downstream instanceof HeldBack;
            this.slot = slot;
            this.provider = provider;
            this.asked = asked;
            this.ignored = ignored;
            this.lastEventAt = new AtomicLong(startedAt);
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            downstream.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long count) {
                    subscription.request(count);
                }

                @Override
                public void cancel() {
                    ended(chunks.stream().anyMatch(StreamChunk::last) ? new StreamEnd.Completed() : new StreamEnd.Cancelled());
                    subscription.cancel();
                }
            });
        }

        @Override
        public void onNext(StreamChunk chunk) {
            chunks.add(chunk);
            if (timer.isPresent()) {
                long at = now();
                delays.add(Duration.ofMillis((at - lastEventAt.getAndSet(at)) / 1_000_000));
            }
            Optional<CassetteSecretException> unmaskable = heldBack && chunk.last() ? ended(new StreamEnd.Completed()) : Optional.empty();
            unmaskable.ifPresentOrElse(downstream::onError, () -> downstream.onNext(chunk));
        }

        @Override
        public void onError(Throwable failure) {
            if (failure instanceof ProviderStreamException refused) {
                noteRefusal(provider, refused.httpStatus(), refused.errorCode());
            }
            ended(failure instanceof ProviderStreamException upstream
                    ? new StreamEnd.ProviderFailure(upstream.httpStatus(), upstream.errorCode(), upstream.getMessage(), upstream.retryable())
                    : new StreamEnd.OtherFailure(failure.getClass().getName(), failure.getMessage()))
                    .ifPresentOrElse(downstream::onError, () -> downstream.onError(failure));
        }

        @Override
        public void onComplete() {
            ended(new StreamEnd.Completed()).ifPresentOrElse(downstream::onError, downstream::onComplete);
        }

        /** Files the exchange. Gives why it cannot be, which the session also keeps for when it closes. */
        private Optional<CassetteSecretException> ended(StreamEnd end) {
            if (filed.compareAndSet(false, true)) {
                try {
                    file(slot, new RecordedInteraction.Stream(provider, asked.request(), chunks, end, delays, ignored, asked.uncheckedOptions()));
                } catch (CassetteSecretException unmaskable) {
                    unfiled = unmaskable;
                }
            }
            return Optional.ofNullable(unfiled);
        }
    }

    /**
     * Takes in a whole live stream and passes on the recording of it. A
     * value to mask can be spread over many chunks, so nothing can be
     * passed on before the last one. The connection is not waited for
     * after that: a provider can leave it open, or reset it.
     */
    private final class HeldBack implements Flow.Subscriber<StreamChunk> {
        private final Flow.Subscriber<? super StreamChunk> downstream;
        private final int slot;
        private final List<StreamChunk> chunks = new CopyOnWriteArrayList<>();
        private final AtomicBoolean passedOn = new AtomicBoolean();
        private volatile Flow.Subscription upstream;

        private HeldBack(Flow.Subscriber<? super StreamChunk> downstream, int slot) {
            this.downstream = downstream;
            this.slot = slot;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            upstream = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(StreamChunk chunk) {
            if (passedOn.get()) {
                return;
            }
            chunks.add(chunk);
            if (chunk.last()) {
                upstream.cancel();
                passOn(Optional.empty());
            }
        }

        @Override
        public void onError(Throwable failure) {
            passOn(Optional.of(failure));
        }

        @Override
        public void onComplete() {
            passOn(Optional.empty());
        }

        private void passOn(Optional<Throwable> failure) {
            if (!passedOn.compareAndSet(false, true)) {
                return;
            }
            recordedStream(slot).ifPresentOrElse(stored -> {
                new ReplayedStream(stored, Optional.empty(), failure.map(live -> AsReplayed.failure(live, stored.end()))).subscribe(downstream);
            }, () -> {
                downstream.onSubscribe(upstream);
                failure.ifPresent(downstream::onError);
            });
        }
    }

    /** Empty when it could not be masked. */
    private synchronized Optional<RecordedInteraction.Stream> recordedStream(int slot) {
        return Optional.ofNullable((RecordedInteraction.Stream) recorded.get(slot));
    }

    /** Configures a {@link CassetteSession}. A store and a name are required. */
    public static final class Builder {

        private CassetteStore store;
        private String name;
        private CassetteMode mode = CassetteMode.REPLAY;
        private MatchRules rules = MatchRules.defaults();
        private Redaction redaction = Redaction.defaults();
        private RecordingEnvironment environment = RecordingEnvironment.system();
        private VirtualClock replayClock;
        private LongSupplier timer;
        private boolean answersAsReplayed;

        private Builder() {
        }

        /** Where the cassette is kept. */
        public Builder store(CassetteStore cassetteStore) {
            this.store = Objects.requireNonNull(cassetteStore, "cassetteStore");
            return this;
        }

        /** The cassette's name in the store, such as {@code RefundAssistantTest/answersARefundQuestion}. One cassette per test. */
        public Builder name(String cassetteName) {
            this.name = CassetteNames.requireValid(cassetteName);
            return this;
        }

        /**
         * {@link CassetteMode#REPLAY} unless set: recording is always an
         * explicit choice. To let a developer choose on the command line,
         * pass {@code RecordingEnvironment.system().mode(CassetteMode.REPLAY)}.
         * Recording is refused on a CI service, unless it is forced (see
         * {@link RecordingEnvironment}).
         */
        public Builder mode(CassetteMode cassetteMode) {
            this.mode = Objects.requireNonNull(cassetteMode, "cassetteMode");
            return this;
        }

        /** How a request is matched to a recording. {@link MatchRules#defaults()} unless set. */
        public Builder matching(MatchRules matchRules) {
            this.rules = Objects.requireNonNull(matchRules, "matchRules");
            return this;
        }

        /**
         * What a recording masks, and what replay masks in a request before
         * comparing it. {@link Redaction#defaults()} unless set. Use the
         * same redaction to replay a cassette as was used to record it.
         */
        public Builder redaction(Redaction cassetteRedaction) {
            this.redaction = Objects.requireNonNull(cassetteRedaction, "cassetteRedaction");
            return this;
        }

        /** Where to look for the variables a CI service sets and the switch that allows recording there. The real environment unless set. */
        public Builder environment(RecordingEnvironment recordingEnvironment) {
            this.environment = Objects.requireNonNull(recordingEnvironment, "recordingEnvironment");
            return this;
        }

        /**
         * While recording, answers with what the cassette will hold: masked
         * values as their placeholders, excluded fields left out. The test
         * then runs its tools and builds its next request from the same
         * values as it will on replay. A stream is passed on once it has
         * ended. Off by default: a recording answers with what the provider
         * sent.
         */
        public Builder answeringAsReplayed() {
            this.answersAsReplayed = true;
            return this;
        }

        /** Stores how long each call and each stream chunk took. Off by default, because timings differ on every recording. */
        public Builder recordTimings() {
            return recordTimings(System::nanoTime);
        }

        Builder recordTimings(LongSupplier nanoTime) {
            this.timer = nanoTime;
            return this;
        }

        /**
         * Spends recorded timings on this clock during replay, so a test
         * can assert on latency and timeouts. Share the clock with the
         * gateway: {@code AetherTestGateway.builder().clock(clock)}.
         * Without it replay is instant.
         */
        public Builder replayTimings(VirtualClock clock) {
            this.replayClock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        /** A test that became a parameterized or repeated one asks for a number after the name its cassette had. */
        private String unnumbered() {
            String before = NUMBERS_OF_INVOCATIONS.matcher(name).replaceFirst("");
            return before.equals(name) || before.isEmpty() || store.read(before).isEmpty() ? ""
                    : "\nThere is a cassette \"" + before + "\" at " + store.locate(before) + ". If it was recorded before this test ran more than once, "
                            + "rename it to \"" + name + "\".";
        }

        public CassetteSession open() {
            if (store == null || name == null) {
                throw new IllegalStateException("A cassette session needs a store and a name: builder().store(...).name(...)");
            }
            Optional<String> content = mode == CassetteMode.RECORD ? Optional.empty() : store.read(name);
            if (mode == CassetteMode.RECORD || (mode == CassetteMode.RECORD_MISSING && content.isEmpty())) {
                Optional<String> ciVariable = environment.ciVariable();
                if (ciVariable.isPresent() && !environment.recordingForcedInCi()) {
                    throw new IllegalStateException("Refusing to record cassette \"" + name + "\": the " + ciVariable.get()
                            + " environment variable is set, "
                            + "and a CI run must only replay.\nRecord on a developer machine and commit the cassette. To record here on purpose, set -D"
                            + RecordingEnvironment.RECORD_IN_CI_PROPERTY + "=true or " + RecordingEnvironment.RECORD_IN_CI_VARIABLE + "=true.");
                }
                return new CassetteSession(this, true, Cassette.of(List.of()));
            }
            String json = content.orElseThrow(() -> new CassetteNotFoundException(
                    "No cassette \"" + name + "\" at " + store.searched(name) + ".\n"
                            + "Replay never calls a provider, so there is nothing to answer with. "
                            + "Record the cassette by running this test once with " + HOW_TO_RECORD + "." + unnumbered()));
            try {
                return new CassetteSession(this, false, Cassette.parse(json));
            } catch (CassetteFormatException unreadable) {
                throw new CassetteFormatException(
                        "Cassette \"" + name + "\" at " + store.locate(name) + " cannot be read. " + unreadable.getMessage(), unreadable);
            }
        }
    }
}
