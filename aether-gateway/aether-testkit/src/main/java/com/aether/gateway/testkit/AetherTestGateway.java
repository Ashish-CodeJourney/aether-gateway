package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.BreakerState;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.CostCalculator;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.router.resilience.ResilientEmbeddingRouter;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.resilience.RetryRules;
import com.aether.gateway.router.resilience.SimulatedTime;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * The Aether router running in-process on providers a test controls. It
 * is built on the production {@code ResilientRouter}, with real circuit
 * breakers and bulkheads, so failover, retries and breaker behaviour are
 * the ones an application gets in production; only the providers and the
 * clock are fake.
 *
 * <pre>{@code
 * MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
 * MockLlm fallback = MockLlm.named("fallback").alwaysReplies("Refund approved");
 * AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);
 *
 * gateway.chat("gpt-4o", "Can I get a refund?").text();   // "Refund approved"
 * gateway.lastCall().servedBy();                          // Optional[fallback]
 * }</pre>
 *
 * It implements the gateway's use-case ports, so application code that
 * takes a {@link ChatCompletionUseCase}, {@link ChatStreamUseCase} or
 * {@link EmbeddingUseCase} can be handed the gateway itself. Every call is
 * logged; see {@link #calls()}.
 *
 * <p>Differences from production, on purpose: providers are tried once
 * unless {@link Builder#maxRetriesPerProvider} says otherwise, retries
 * never wait, a circuit opens after two failures in a row ({@link CircuitSettings#forTests()}),
 * and time only passes when a mock simulates latency or the test advances
 * {@link #clock()}.
 *
 * <p>Each gateway owns all of its state. Create one per test.
 */
public final class AetherTestGateway implements ChatCompletionUseCase, ChatStreamUseCase, EmbeddingUseCase, AutoCloseable {

    private static final String CLOSED = "This test gateway is closed. Each test gets its own gateway; do not keep one in a static or shared field.";
    private static final Usage NO_USAGE = new Usage(0, 0, 0);

    private record QuotaGate(QuotaPort port, ApiKeyContext key, TokenEstimator estimator) {
    }

    private final Map<String, ProviderAdapter> providers;
    private final VirtualClock clock;
    private final CallRecorder recorder;
    private final CircuitBreakerRegistry breakers;
    private final ResilientRouter router;
    private final ResilientEmbeddingRouter embeddingRouter;
    private final Optional<CostModelPort> costModel;
    private final Optional<QuotaGate> quota;
    private final Set<String> forcedOpen = ConcurrentHashMap.newKeySet();
    private final AtomicInteger reservations = new AtomicInteger();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean unmatchedExpected = new AtomicBoolean();

    private AetherTestGateway(Builder builder) {
        this.providers = Map.copyOf(builder.providers);
        this.clock = builder.clock;
        this.recorder = new CallRecorder(clock);
        this.costModel = builder.costModel();
        this.quota = builder.quotaGate();

        Map<String, ProviderAdapter> recorded = new LinkedHashMap<>();
        builder.providers.forEach((name, adapter) -> {
            if (adapter instanceof MockLlm mock) {
                mock.useClock(clock);
            }
            recorded.put(name, new RecordingAdapter(adapter, recorder, clock));
        });
        HarnessRouting routing = new HarnessRouting(recorded, Map.copyOf(builder.routes), Map.copyOf(builder.providerTimeouts));

        CircuitSettings circuit = builder.circuit;
        this.breakers = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom()
                .slidingWindowSize(circuit.slidingWindowSize())
                .minimumNumberOfCalls(circuit.minimumNumberOfCalls())
                .failureRateThreshold(circuit.failureRatePercent())
                .waitDurationInOpenState(circuit.openFor())
                .permittedNumberOfCallsInHalfOpenState(circuit.halfOpenProbes())
                .clock(clock)
                .build());
        breakers.getEventPublisher().onEntryAdded(added -> {
            if (isForcedOpen(added.getAddedEntry().getName())) {
                added.getAddedEntry().transitionToForcedOpenState();
            }
        });
        BulkheadRegistry bulkheads = BulkheadRegistry.of(BulkheadConfig.custom().maxConcurrentCalls(builder.maxConcurrentCalls).build());
        RetryRules rules = new RetryRules(new RetryBackoff(0, 0), builder.maxRetriesPerProvider, builder.maxRetryAfterWait);
        SimulatedTime time = new SimulatedTime() {
            @Override
            public long getAsLong() {
                return clock.nanoTime();
            }

            @Override
            public void pass(Duration duration) {
                clock.advance(duration);
            }
        };
        this.router = builder.limits == null
                ? new ResilientRouter(routing, breakers, bulkheads, rules, builder.timeoutBudget, null, time)
                : new ResilientRouter(routing, breakers, bulkheads, rules, builder.limits, null, time);
        this.embeddingRouter = builder.limits == null
                ? new ResilientEmbeddingRouter(routing, breakers, bulkheads, rules, builder.timeoutBudget, null, time)
                : new ResilientEmbeddingRouter(routing, breakers, bulkheads, rules, builder.limits, null, time);
    }

    /**
     * A gateway on these providers. Any model name routes to them in the
     * order given, the first being the primary, and each provider is sent
     * the model name the caller used.
     */
    public static AetherTestGateway of(ProviderAdapter... providersInFailoverOrder) {
        return builder().providers(providersInFailoverOrder).build();
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Sends one user message to this model or route alias, not streamed. */
    public ChatResult chat(String model, String userMessage) {
        return chat(new ChatCompletionRequest(model, List.of(new ChatMessage("user", userMessage)), false));
    }

    /** Sends this request, not streamed. */
    public ChatResult chat(ChatCompletionRequest request) {
        return new ChatResult(complete(request));
    }

    /** Sends one user message to this model or route alias as a stream and reads the stream to its end. */
    public StreamResult stream(String model, String userMessage) {
        return StreamResult.of(stream(new ChatCompletionRequest(model, List.of(new ChatMessage("user", userMessage)), true)));
    }

    /** Embeds these texts with this model or route alias. */
    public EmbeddingOutcome embed(String model, String... inputs) {
        return embed(new EmbeddingRequest(model, List.of(inputs), null));
    }

    @Override
    public ProviderResponse complete(ChatCompletionRequest request) {
        return complete(request, ProviderAttemptObserver.NOOP);
    }

    @Override
    public ProviderResponse complete(ChatCompletionRequest request, ProviderAttemptObserver attempts) {
        requireOpen();
        CallRecorder.OpenCall call = recorder.open(Operation.CHAT, request.model());
        Optional<Reservation> reservation = reserve(request);
        if (reservation.isPresent() && reservation.get().rejection().isPresent()) {
            ProviderResponse.ProviderError refusal = reservation.get().rejection().get();
            call.finish(List.of(), Optional.empty(), Optional.of(refusal.errorCode()), NO_USAGE, this::costOf);
            return refusal;
        }
        try {
            ProviderResponse response = router.complete(request, call.observing(attempts));
            Usage usage = switch (response) {
                case ProviderResponse.Completion completion -> usageOrNone(completion.response().usage());
                case ProviderResponse.ProviderError blocked -> blocked.usage().orElse(NO_USAGE);
                case StreamChunk chunk -> NO_USAGE;
            };
            reservation.ifPresent(reserved -> reserved.settle(usage.totalTokens()));
            call.finish(call.attempts(), servedBy(response), errorCode(response), usage, this::costOf);
            return response;
        } catch (RuntimeException | Error failure) {
            reservation.ifPresent(reserved -> reserved.settle(0));
            call.finish(call.attempts(), Optional.empty(), Optional.of(failure.getClass().getSimpleName()), NO_USAGE, this::costOf);
            throw failure;
        }
    }

    @Override
    public Flow.Publisher<StreamChunk> stream(ChatCompletionRequest request) {
        return stream(request, ProviderAttemptObserver.NOOP);
    }

    @Override
    public Flow.Publisher<StreamChunk> stream(ChatCompletionRequest request, ProviderAttemptObserver attempts) {
        requireOpen();
        return new StreamOfCalls(() -> {
            if (closed.get()) {
                throw new IllegalStateException(CLOSED + " A stream is a call when it is read: read the stream before its test ends.");
            }
            return streamedCall(request, attempts);
        });
    }

    private AttributedStream streamedCall(ChatCompletionRequest request, ProviderAttemptObserver attempts) {
        CallRecorder.OpenCall call = recorder.open(Operation.STREAM, request.model());
        Optional<Reservation> reservation = reserve(request);
        if (reservation.isPresent() && reservation.get().rejection().isPresent()) {
            ProviderResponse.ProviderError refusal = reservation.get().rejection().get();
            call.finish(List.of(), Optional.empty(), Optional.of(refusal.errorCode()), NO_USAGE, this::costOf);
            return new LoggedStream(
                    new ScriptedStream(clock, List.of(), Duration.ZERO, Duration.ZERO,
                            Optional.of(() -> new ProviderStreamException(refusal.httpStatus(), refusal.errorCode(), refusal.message(), false)),
                            Duration.ZERO),
                    end -> {
                    });
        }
        try {
            Flow.Publisher<StreamChunk> routed = router.stream(request, call.observing(attempts));
            return new LoggedStream(routed, end -> {
                Usage usage = end.usage().orElse(NO_USAGE);
                reservation.ifPresent(reserved -> reserved.settle(end.usage().map(usageReported -> (long) usageReported.totalTokens())
                        .orElse(end.endedBeforeItsFirstChunk() ? 0 : reserved.estimatedTokens())));
                Optional<String> servedBy = routed instanceof AttributedStream attributed
                        ? attributed.attribution().map(StreamAttribution::servedByProvider)
                        : Optional.empty();
                call.finish(call.attempts(), servedBy, end.errorCode(), usage, this::costOf);
            });
        } catch (RuntimeException | Error failure) {
            reservation.ifPresent(reserved -> reserved.settle(0));
            call.finish(call.attempts(), Optional.empty(), Optional.of(failure.getClass().getSimpleName()), NO_USAGE, this::costOf);
            throw failure;
        }
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request) {
        return embed(request, ProviderAttemptObserver.NOOP);
    }

    @Override
    public EmbeddingOutcome embed(EmbeddingRequest request, ProviderAttemptObserver observer) {
        requireOpen();
        CallRecorder.OpenCall call = recorder.open(Operation.EMBEDDING, request.model());
        EmbeddingOutcome outcome = embeddingRouter.embed(request, call.observing(observer));
        List<Attempt> attempts = call.attempts();
        switch (outcome) {
            case EmbeddingOutcome.Success success -> call.finish(attempts, Optional.ofNullable(success.servedByProvider()), Optional.empty(),
                    new Usage(success.response().promptTokens(), 0, success.response().promptTokens()), this::costOf);
            case EmbeddingOutcome.Failure failure -> call.finish(attempts, Optional.empty(), Optional.of(failure.error().errorCode()),
                    NO_USAGE, this::costOf);
        }
        return outcome;
    }

    /** Every call that has finished, oldest first. */
    public List<GatewayCall> calls() {
        return recorder.calls();
    }

    /** The call that finished most recently. Fails if there is none. */
    public GatewayCall lastCall() {
        List<GatewayCall> finished = calls();
        if (finished.isEmpty()) {
            throw new AssertionError("No call has gone through this gateway yet");
        }
        return finished.getLast();
    }

    /** Every exchange with a provider adapter, mock or not, in the order they began. */
    public List<ProviderInteraction> providerInteractions() {
        return recorder.interactions();
    }

    /** The clock this gateway and its mocks run on. Advance it to let a circuit breaker's open period pass. */
    public VirtualClock clock() {
        return clock;
    }

    /** The mock registered under this provider name. */
    public MockLlm mock(String providerName) {
        if (providers.get(providerName) instanceof MockLlm mock) {
            return mock;
        }
        List<String> mocks = providers.entrySet().stream()
                .filter(entry -> entry.getValue() instanceof MockLlm)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
        throw new IllegalArgumentException(
                "No mock provider named \"" + providerName + "\" in this gateway. Mock providers: " + mocks);
    }

    /** The errors every mock in this gateway threw for requests no rule matched, so a test that swallowed one can still be failed. */
    public List<UnmatchedRequestError> unmatchedRequests() {
        return providers.values().stream()
                .filter(MockLlm.class::isInstance)
                .map(MockLlm.class::cast)
                .flatMap(mock -> mock.unmatchedRequests().stream())
                .toList();
    }

    /**
     * Says that this test sends requests no rule matches, on purpose. A
     * test under {@code @AetherTest} then does not fail for them when it
     * ends, and fails if none came. It accepts every unmatched request of
     * the test, not only the next one: to be sure which ones came, assert
     * on {@link #unmatchedRequests()}. Each such request still throws
     * {@link UnmatchedRequestError}.
     */
    public void expectUnmatchedRequests() {
        unmatchedExpected.set(true);
    }

    /**
     * Why a test on this gateway should fail when it ends, because of
     * requests no rule matched: one came that the test did not expect, or
     * {@link #expectUnmatchedRequests()} was called and none came. The
     * JUnit extension checks this after each test; without it, a test can
     * check it itself.
     */
    public Optional<AssertionError> unmatchedRequestFailure() {
        List<UnmatchedRequestError> unmatched = unmatchedRequests();
        if (unmatchedExpected.get()) {
            return unmatched.isEmpty()
                    ? Optional.of(new AssertionError(
                            "The test called expectUnmatchedRequests(), but every request a MockLlm received matched a scripted rule."))
                    : Optional.empty();
        }
        if (unmatched.isEmpty()) {
            return Optional.empty();
        }
        AssertionError failure = new AssertionError(
                "A MockLlm received a request that no scripted rule matches, and the test did not fail on it. "
                        + "Was the error caught? A test that means to send one calls expectUnmatchedRequests() on its gateway.\n\n"
                        + unmatched.getFirst().getMessage(), unmatched.getFirst());
        unmatched.stream().skip(1).forEach(failure::addSuppressed);
        return Optional.of(failure);
    }

    /** The state of the breaker for this provider and upstream model; {@code CLOSED} if it has not been used yet. */
    public BreakerState circuitState(String provider, String model) {
        return breakers.find(provider + ":" + model)
                .map(CircuitBreaker::getState)
                .map(state -> switch (state) {
                    case OPEN, FORCED_OPEN -> BreakerState.OPEN;
                    case HALF_OPEN -> BreakerState.HALF_OPEN;
                    case CLOSED, DISABLED, METRICS_ONLY -> BreakerState.CLOSED;
                })
                .orElse(forcedOpen.contains(provider) ? BreakerState.OPEN : BreakerState.CLOSED);
    }

    /** Holds this provider's circuit open for every model until {@link #closeCircuit}, so the router skips it. */
    public void openCircuit(String provider) {
        requireProvider(provider);
        forcedOpen.add(provider);
        breakersOf(provider).forEach(CircuitBreaker::transitionToForcedOpenState);
    }

    /** Closes this provider's circuit for every model and forgets its failures and any wait it asked for, so the router calls it again. */
    public void closeCircuit(String provider) {
        requireProvider(provider);
        forcedOpen.remove(provider);
        router.forgetFailures(provider);
        embeddingRouter.forgetFailures(provider);
    }

    /**
     * Forgets what earlier calls taught this gateway about its providers,
     * for a gateway that several tests share: every circuit is closed with
     * nothing counted, one held open with {@link #openCircuit} too, and no
     * provider is passed over because it had asked for a wait. The scripts
     * and requests of the mocks, the call log, the quota and the clock
     * stay as they are. {@code @AetherTest} needs no such call: it creates
     * a gateway for each test.
     */
    public void forgetFailures() {
        forcedOpen.clear();
        router.forgetFailures();
        embeddingRouter.forgetFailures();
    }

    /** Marks the gateway finished; later calls are refused. */
    @Override
    public void close() {
        closed.set(true);
    }

    private record Reservation(QuotaGate gate, String requestId, long estimatedTokens, Optional<ProviderResponse.ProviderError> rejection) {
        void settle(long actualTokens) {
            gate.port().reconcile(gate.key().keyId(), requestId, actualTokens);
            gate.port().releaseConcurrencySlot(gate.key().keyId(), requestId);
        }
    }

    private Optional<Reservation> reserve(ChatCompletionRequest request) {
        return quota.map(gate -> {
            String requestId = "testkit-" + reservations.incrementAndGet();
            long estimate = gate.estimator().estimatePessimisticTotal(request);
            return switch (gate.port().checkAndReserve(gate.key(), requestId, estimate)) {
                case QuotaDecision.Allowed allowed -> new Reservation(gate, requestId, estimate, Optional.empty());
                case QuotaDecision.Rejected rejected -> new Reservation(gate, requestId, estimate, Optional.of(
                        new ProviderResponse.ProviderError(rejected.reason(), "Quota exceeded: " + rejected.reason(), 429, false, 0, List.of())));
            };
        });
    }

    private Optional<BigDecimal> costOf(Attempt served) {
        return costModel
                .flatMap(prices -> served.interaction().filter(ProviderInteraction.Embedding.class::isInstance).isPresent()
                        ? prices.inputOnlyPricingFor(served.provider(), served.model())
                        : prices.pricingFor(served.provider(), served.model()))
                .flatMap(pricing -> usageOf(served).map(usage -> CostCalculator.costUsd(pricing, usage)));
    }

    private static Optional<Usage> usageOf(Attempt served) {
        return served.interaction().flatMap(interaction -> switch (interaction) {
            case ProviderInteraction.Chat chat -> chat.response() instanceof ProviderResponse.Completion completion
                    ? Optional.ofNullable(completion.response().usage())
                    : Optional.<Usage>empty();
            case ProviderInteraction.Stream stream -> stream.chunks().stream()
                    .map(StreamChunk::usage).filter(Objects::nonNull).reduce((first, later) -> later);
            case ProviderInteraction.Embedding embedding -> embedding.outcome() instanceof EmbeddingOutcome.Success success
                    ? Optional.of(new Usage(success.response().promptTokens(), 0, success.response().promptTokens()))
                    : Optional.<Usage>empty();
        });
    }

    private static Usage usageOrNone(Usage usage) {
        return usage == null ? NO_USAGE : usage;
    }

    private static Optional<String> servedBy(ProviderResponse response) {
        return response instanceof ProviderResponse.Completion completion
                ? Optional.ofNullable(completion.servedByProvider())
                : Optional.empty();
    }

    private static Optional<String> errorCode(ProviderResponse response) {
        return response instanceof ProviderResponse.ProviderError failure ? Optional.of(failure.errorCode()) : Optional.empty();
    }

    private boolean isForcedOpen(String breakerName) {
        return forcedOpen.stream().anyMatch(provider -> breakerName.startsWith(provider + ":"));
    }

    private Stream<CircuitBreaker> breakersOf(String provider) {
        return breakers.getAllCircuitBreakers().stream().filter(breaker -> breaker.getName().startsWith(provider + ":"));
    }

    private void requireProvider(String provider) {
        if (!providers.containsKey(provider)) {
            throw new IllegalArgumentException(
                    "No provider named \"" + provider + "\" in this gateway. Providers: " + providers.keySet().stream().sorted().toList());
        }
    }

    private void requireOpen() {
        if (closed.get()) {
            throw new IllegalStateException(CLOSED);
        }
    }

    private record StreamEnd(Optional<String> errorCode, Optional<Usage> usage, boolean endedBeforeItsFirstChunk) {
    }

    /** Makes a call of its own for every subscription, and none before, as the router does. It speaks of the latest. */
    private static final class StreamOfCalls implements AttributedStream {
        private final Supplier<AttributedStream> call;
        private final AtomicReference<AttributedStream> latest = new AtomicReference<>();

        private StreamOfCalls(Supplier<AttributedStream> call) {
            this.call = call;
        }

        @Override
        public Optional<StreamAttribution> attribution() {
            return Optional.ofNullable(latest.get()).flatMap(AttributedStream::attribution);
        }

        @Override
        public void subscribe(Flow.Subscriber<? super StreamChunk> subscriber) {
            AttributedStream started = call.get();
            latest.set(started);
            started.subscribe(subscriber);
        }
    }

    /** Passes a routed stream through and logs the call when it ends, by completion, failure or cancellation. */
    private static final class LoggedStream implements AttributedStream {
        private final Flow.Publisher<StreamChunk> routed;
        private final Consumer<StreamEnd> whenEnded;

        private LoggedStream(Flow.Publisher<StreamChunk> routed, Consumer<StreamEnd> whenEnded) {
            this.routed = routed;
            this.whenEnded = whenEnded;
        }

        @Override
        public Optional<StreamAttribution> attribution() {
            return routed instanceof AttributedStream attributed ? attributed.attribution() : Optional.empty();
        }

        @Override
        public void subscribe(Flow.Subscriber<? super StreamChunk> subscriber) {
            List<StreamChunk> seen = new CopyOnWriteArrayList<>();
            AtomicBoolean logged = new AtomicBoolean();
            Consumer<Throwable> failed = failure -> {
                if (logged.compareAndSet(false, true)) {
                    whenEnded.accept(failure instanceof ProviderStreamException provider
                            ? new StreamEnd(Optional.of(provider.errorCode()), provider.usage(), seen.isEmpty())
                            : new StreamEnd(Optional.of(failure.getClass().getSimpleName()), Optional.empty(), seen.isEmpty()));
                }
            };
            Consumer<Optional<String>> end = errorCode -> {
                if (logged.compareAndSet(false, true)) {
                    Optional<Usage> usage = seen.stream().map(StreamChunk::usage).filter(Objects::nonNull).reduce((first, later) -> later);
                    whenEnded.accept(new StreamEnd(errorCode, usage, errorCode.isPresent() && seen.isEmpty()));
                }
            };
            routed.subscribe(new Flow.Subscriber<>() {
                @Override
                public void onSubscribe(Flow.Subscription subscription) {
                    subscriber.onSubscribe(new Flow.Subscription() {
                        @Override
                        public void request(long count) {
                            subscription.request(count);
                        }

                        @Override
                        public void cancel() {
                            subscription.cancel();
                            end.accept(seen.stream().anyMatch(StreamChunk::last) ? Optional.empty() : Optional.of("cancelled"));
                        }
                    });
                }

                @Override
                public void onNext(StreamChunk chunk) {
                    seen.add(chunk);
                    subscriber.onNext(chunk);
                }

                @Override
                public void onError(Throwable failure) {
                    failed.accept(failure);
                    subscriber.onError(failure);
                }

                @Override
                public void onComplete() {
                    end.accept(Optional.empty());
                    subscriber.onComplete();
                }
            });
        }
    }

    /** Configures an {@link AetherTestGateway}. */
    public static final class Builder {

        private static final String TEST_KEY_ID = "testkit";

        private final Map<String, ProviderAdapter> providers = new LinkedHashMap<>();
        private final Map<String, RouteConfig> routes = new LinkedHashMap<>();
        private final List<ModelPricing> prices = new ArrayList<>();
        private VirtualClock clock = new VirtualClock();
        private CircuitSettings circuit = CircuitSettings.forTests();
        private int maxRetriesPerProvider;
        private final Map<String, TimeoutOverrides> providerTimeouts = new LinkedHashMap<>();
        private int maxConcurrentCalls = 50;
        private Duration maxRetryAfterWait = RetryRules.DEFAULT_MAX_RETRY_AFTER_WAIT;
        private Duration timeoutBudget = UpstreamTimeouts.DEFAULTS.request();
        private UpstreamTimeouts limits;
        private CostModelPort explicitCostModel;
        private QuotaPort quotaPort;
        private ApiKeyContext apiKey;
        private long assumedMaxOutputTokens;

        private Builder() {
        }

        /** Adds a provider: a {@link MockLlm}, or any other adapter. The order providers are added is the default failover order. */
        public Builder provider(ProviderAdapter adapter) {
            if (providers.putIfAbsent(adapter.providerName(), adapter) != null) {
                throw new IllegalArgumentException(
                        "Two providers are named \"" + adapter.providerName() + "\"; provider names must be unique");
            }
            return this;
        }

        /** Adds several providers, in failover order. */
        public Builder providers(ProviderAdapter... adapters) {
            Stream.of(adapters).forEach(this::provider);
            return this;
        }

        /**
         * Routes this model alias to these providers, tried in this order.
         * Each is sent the alias as its model name. Once any route is
         * declared, a model without one is an {@code unknown_route}.
         */
        public Builder route(String alias, String... providersInFailoverOrder) {
            return route(new RouteConfig(alias, Stream.of(providersInFailoverOrder)
                    .map(provider -> new ChainMember(provider, alias, null))
                    .toList()));
        }

        /** Adds a route with full control: an upstream model per provider, and weights. */
        public Builder route(RouteConfig route) {
            routes.put(route.alias(), route);
            return this;
        }

        /**
         * How many times a provider is retried after a retryable failure
         * before the router moves on. 0 by default, so that a test scripts
         * one failure to see a failover and counts one call; the starter
         * uses 1 ({@code aether.routing.retries.per-provider}).
         */
        public Builder maxRetriesPerProvider(int retries) {
            if (retries < 0) {
                throw new IllegalArgumentException("retries must not be negative, got " + retries);
            }
            this.maxRetriesPerProvider = retries;
            return this;
        }

        /**
         * The longest {@code Retry-After} a retry waits for, and the
         * longest a provider is left alone by other calls after asking for
         * a wait: 10 seconds by default, as in the gateway and the starter
         * ({@code aether.routing.retry-after.max-wait}). Zero turns both
         * off.
         */
        public Builder maxRetryAfterWait(Duration longest) {
            this.maxRetryAfterWait = Durations.requireNotNegative(longest, "the longest Retry-After wait");
            return this;
        }

        /**
         * The time one call may spend across all its attempts, on the
         * virtual clock: 10 minutes by default, as in the gateway and the
         * starter ({@code aether.routing.timeouts.request}). An attempt
         * that takes longer than what is left of it, or than the
         * gateway's default limit on one attempt (5 minutes), is a
         * {@code provider_timeout}.
         */
        public Builder timeoutBudget(Duration budget) {
            this.timeoutBudget = Durations.requireNotNegative(budget, "the timeout budget");
            this.limits = null;
            return this;
        }

        /**
         * Every limit on upstream calls at once, on the virtual clock, as
         * an application sets them with {@code aether.routing.timeouts.*}.
         * It replaces {@link #timeoutBudget}; whichever is called last
         * counts.
         */
        public Builder upstreamTimeouts(UpstreamTimeouts timeouts) {
            this.limits = Objects.requireNonNull(timeouts, "timeouts");
            return this;
        }

        /** The limits this provider sets for itself, as in its {@code timeouts:} block in a routing file. */
        public Builder providerTimeouts(String provider, TimeoutOverrides timeouts) {
            providerTimeouts.put(provider, Objects.requireNonNull(timeouts, "timeouts"));
            return this;
        }

        /** How many calls each provider serves at once before the router passes it over. 50 by default. */
        public Builder maxConcurrentCalls(int calls) {
            if (calls < 1) {
                throw new IllegalArgumentException("maxConcurrentCalls must be at least 1, got " + calls);
            }
            this.maxConcurrentCalls = calls;
            return this;
        }

        /** Circuit breaker settings. {@link CircuitSettings#forTests()} by default. */
        public Builder circuitBreaker(CircuitSettings settings) {
            this.circuit = Objects.requireNonNull(settings, "settings");
            return this;
        }

        /** A price per million tokens, in USD, for one provider and upstream model, so calls it serves get an estimated cost. */
        public Builder price(String provider, String model, String inputUsdPerMillionTokens, String outputUsdPerMillionTokens) {
            prices.add(new ModelPricing(provider, model, new BigDecimal(inputUsdPerMillionTokens), new BigDecimal(outputUsdPerMillionTokens)));
            return this;
        }

        /** A whole cost model. Prices given with {@link #price} are looked up first. */
        public Builder costModel(CostModelPort model) {
            this.explicitCostModel = model;
            return this;
        }

        /**
         * Checks every chat and stream call against this quota before
         * routing it, and charges the tokens used afterwards, as the
         * gateway server does. A rejected call ends with a 429 carrying
         * the rejection reason and reaches no provider.
         */
        public Builder quota(QuotaPort port) {
            this.quotaPort = port;
            return this;
        }

        /** The API key calls are made with, for a quota that reads limits from it. */
        public Builder apiKey(ApiKeyContext key) {
            this.apiKey = key;
            return this;
        }

        /** Gives the test key this monthly token budget, enforced by {@link TestQuota#enforcingBudgets()} unless another quota is set. */
        public Builder monthlyTokenBudget(long tokens) {
            this.apiKey = new ApiKeyContext(TEST_KEY_ID, null, null, tokens);
            return this;
        }

        /**
         * Output tokens assumed when reserving budget for a request that
         * sets no {@code max_tokens}. 0 by default, so a reservation is
         * just the estimated prompt size; the gateway server assumes more.
         */
        public Builder assumedMaxOutputTokens(long tokens) {
            this.assumedMaxOutputTokens = tokens;
            return this;
        }

        /** The clock to run on, to share one between gateways or start at a chosen instant. */
        public Builder clock(VirtualClock virtualClock) {
            this.clock = Objects.requireNonNull(virtualClock, "virtualClock");
            return this;
        }

        public AetherTestGateway build() {
            if (providers.isEmpty()) {
                throw new IllegalStateException("A test gateway needs at least one provider");
            }
            routes.values().forEach(route -> route.chain().stream()
                    .map(ChainMember::provider)
                    .filter(provider -> !providers.containsKey(provider))
                    .findFirst()
                    .ifPresent(missing -> {
                        throw new IllegalStateException("Route \"" + route.alias() + "\" uses provider \"" + missing
                                + "\", which this gateway does not have. Providers: " + providers.keySet().stream().sorted().toList());
                    }));
            providerTimeouts.keySet().stream()
                    .filter(provider -> !providers.containsKey(provider))
                    .findFirst()
                    .ifPresent(missing -> {
                        throw new IllegalStateException("Timeouts are set for provider \"" + missing
                                + "\", which this gateway does not have. Providers: " + providers.keySet().stream().sorted().toList());
                    });
            return new AetherTestGateway(this);
        }

        private Optional<CostModelPort> costModel() {
            if (prices.isEmpty() && explicitCostModel == null) {
                return Optional.empty();
            }
            List<ModelPricing> listed = List.copyOf(prices);
            CostModelPort own = (provider, model) -> listed.stream()
                    .filter(pricing -> pricing.provider().equals(provider) && pricing.model().equals(model))
                    .findFirst();
            return Optional.of(explicitCostModel == null ? own : own.withFallback(explicitCostModel));
        }

        private Optional<QuotaGate> quotaGate() {
            if (quotaPort == null && apiKey == null) {
                return Optional.empty();
            }
            QuotaPort port = quotaPort != null ? quotaPort : TestQuota.enforcingBudgets();
            ApiKeyContext key = apiKey != null ? apiKey : new ApiKeyContext(TEST_KEY_ID, null, null, null);
            return Optional.of(new QuotaGate(port, key, new TokenEstimator(assumedMaxOutputTokens)));
        }
    }
}
