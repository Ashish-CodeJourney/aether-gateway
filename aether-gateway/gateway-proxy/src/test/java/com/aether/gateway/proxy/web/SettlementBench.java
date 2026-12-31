package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.CustomerSpendPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PayloadLimitsPort;
import com.aether.gateway.core.port.PiiPolicyLookupPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.proxy.web.anthropic.AnthropicMessagesController;
import com.aether.gateway.proxy.web.responses.ResponsesController;
import com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore;
import com.aether.gateway.quota.inmemory.InMemoryCustomerSpend;
import com.aether.gateway.quota.inmemory.InMemoryQuotaAdapter;
import com.aether.gateway.router.resilience.ResilientEmbeddingRouter;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.resilience.RetryRules;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.InstantSource;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The gateway's endpoints on its own router and in-memory quota, with a
 * provider the test scripts, and a record of every call made to the quota
 * and the customer budget. Each field can be replaced before the first call.
 */
final class SettlementBench {

    static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000254";
    static final long MONTHLY_TOKENS = 1_000_000_000L;
    static final Usage USED = Usage.of(30, 12);
    /** The generous bound of everything that is waited for. */
    static final Duration SOON = Duration.ofSeconds(20);
    private static final String RAW_KEY = "sk-test";

    enum Endpoint {
        CHAT(false), CHAT_STREAMED(true), MESSAGES(false), MESSAGES_STREAMED(true), RESPONSES(false), RESPONSES_STREAMED(true),
        EMBEDDINGS(false);

        final boolean streamed;

        Endpoint(boolean streamed) {
            this.streamed = streamed;
        }
    }

    /** What the only provider does with each call; it says when it has been called. */
    static class Provider implements ProviderAdapter {
        final CountDownLatch called = new CountDownLatch(1);

        @Override
        public String providerName() {
            return "only";
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return request.options().seed() == null ? Set.of() : Set.of(RequestParameter.SEED);
        }

        @Override
        public final ProviderResponse invoke(ChatCompletionRequest request) {
            called.countDown();
            return answer();
        }

        @Override
        public final Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(chunks().doOnSubscribe(subscribed -> called.countDown()));
        }

        @Override
        public final EmbeddingOutcome embed(EmbeddingRequest request) {
            called.countDown();
            return switch (answer()) {
                case ProviderResponse.Completion completion -> new EmbeddingOutcome.Success(new EmbeddingResponse(
                        request.model(), List.of(new Embedding(0, List.of(0.1f))), completion.response().usage().totalTokens()));
                case ProviderResponse.ProviderError error -> new EmbeddingOutcome.Failure(error);
                case ProviderResponse.StreamChunk chunk -> throw new AssertionError(chunk);
            };
        }

        ProviderResponse answer() {
            return completion();
        }

        Flux<ProviderResponse.StreamChunk> chunks() {
            return Flux.just(chunk("hi"), lastChunk());
        }
    }

    static Provider answers() {
        return new Provider();
    }

    static Provider failsWith(UpstreamFailure failure) {
        return new Provider() {
            @Override
            ProviderResponse answer() {
                return failure.asProviderError();
            }

            @Override
            Flux<ProviderResponse.StreamChunk> chunks() {
                return Flux.error(failure.asStreamException());
            }
        };
    }

    static Provider neverAnswers() {
        return streaming(Flux.never());
    }

    /** Sends these chunks when streamed; a call that is not streamed never answers. */
    static Provider streaming(Flux<ProviderResponse.StreamChunk> chunks) {
        return new Provider() {
            @Override
            ProviderResponse answer() {
                try {
                    new CountDownLatch(1).await();
                    throw new AssertionError("cannot be reached");
                } catch (InterruptedException e) {
                    throw new java.util.concurrent.CancellationException("interrupted");
                }
            }

            @Override
            Flux<ProviderResponse.StreamChunk> chunks() {
                return chunks;
            }
        };
    }

    static Provider throwing(RuntimeException failure) {
        return new Provider() {
            @Override
            ProviderResponse answer() {
                throw failure;
            }

            @Override
            Flux<ProviderResponse.StreamChunk> chunks() {
                throw failure;
            }
        };
    }

    static ProviderResponse.Completion completion() {
        return new ProviderResponse.Completion(new ChatCompletionResponse("r1", "chat.completion", 1L, "m",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), USED));
    }

    static ProviderResponse.StreamChunk chunk(String text) {
        return new ProviderResponse.StreamChunk("s", 0, text, false);
    }

    static ProviderResponse.StreamChunk lastChunk() {
        return new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop", USED);
    }

    /** The in-memory quota, recording what it is asked. */
    static final class Ledger implements QuotaPort {
        private final InMemoryQuotaAdapter quota = new InMemoryQuotaAdapter(InstantSource.system());
        final List<String> calls = new CopyOnWriteArrayList<>();
        final java.util.Set<String> open = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final java.util.Set<String> slots = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final List<String> wrong = new CopyOnWriteArrayList<>();
        final java.util.Set<String> calledOn = java.util.concurrent.ConcurrentHashMap.newKeySet();
        final List<String> renewed = new CopyOnWriteArrayList<>();
        final AtomicInteger renewals = new AtomicInteger();
        volatile Runnable beforeRenewing = () -> { };
        volatile long estimate;
        volatile Runnable beforeReserving = () -> { };
        volatile Runnable beforeSettling = () -> { };

        @Override
        public QuotaDecision checkAndReserve(ApiKeyContext key, String requestId, long estimatedTokens) {
            calledOn.add(Thread.currentThread().getName());
            beforeReserving.run();
            QuotaDecision decision = quota.checkAndReserve(key, requestId, estimatedTokens);
            if (decision instanceof QuotaDecision.Allowed) {
                estimate = estimatedTokens;
                open.add(requestId);
                slots.add(requestId);
                calls.add("reserve");
            }
            return decision;
        }

        @Override
        public void reconcile(String keyId, String requestId, long actualTokens) {
            calledOn.add(Thread.currentThread().getName());
            calls.add("settle at " + actualTokens);
            if (!open.remove(requestId)) {
                wrong.add("settled without a reservation: " + requestId);
            }
            beforeSettling.run();
            quota.reconcile(keyId, requestId, actualTokens);
        }

        @Override
        public void releaseConcurrencySlot(String keyId, String requestId) {
            calls.add("free the slot");
            if (!slots.remove(requestId)) {
                wrong.add("freed without a slot: " + requestId);
            }
            beforeSettling.run();
            quota.releaseConcurrencySlot(keyId, requestId);
        }

        @Override
        public void renewConcurrencySlots(String keyId, Collection<String> requestIds) {
            renewals.incrementAndGet();
            beforeRenewing.run();
            renewed.addAll(requestIds);
            quota.renewConcurrencySlots(keyId, requestIds);
        }

        long usedTokens() {
            var unlimited = new ApiKeyContext(KEY_ID, null, null, MONTHLY_TOKENS);
            var probe = (QuotaDecision.Allowed) quota.checkAndReserve(unlimited, "probe", 0);
            quota.reconcile(KEY_ID, "probe", 0);
            return MONTHLY_TOKENS - probe.remainingMonthlyTokens();
        }

        /** How many requests the key could have in flight of {@code limit}. */
        long freeSlots(int limit) {
            var limited = new ApiKeyContext(KEY_ID, null, limit, null);
            List<String> taken = java.util.stream.IntStream.range(0, limit).mapToObj(slot -> "probe-" + slot)
                    .takeWhile(id -> quota.checkAndReserve(limited, id, 0) instanceof QuotaDecision.Allowed).toList();
            taken.forEach(id -> quota.releaseConcurrencySlot(KEY_ID, id));
            return taken.size();
        }
    }

    /** The in-memory customer spend, recording what is held and released. */
    static final class Spend implements CustomerSpendPort {
        private final InMemoryCustomerSpend spend = new InMemoryCustomerSpend();
        final List<String> calls = new CopyOnWriteArrayList<>();
        final List<String> renewed = new CopyOnWriteArrayList<>();
        final AtomicInteger renewals = new AtomicInteger();
        volatile Runnable beforeReleasing = () -> { };

        @Override
        public boolean reserve(String keyId, String customerId, String requestId, BigDecimal limitUsd, BigDecimal estimateUsd) {
            boolean admitted = spend.reserve(keyId, customerId, requestId, limitUsd, estimateUsd);
            if (admitted) {
                calls.add("hold");
            }
            return admitted;
        }

        @Override
        public void release(String requestId) {
            calls.add("release");
            beforeReleasing.run();
            spend.release(requestId);
        }

        @Override
        public void renewAll(Collection<String> requestIds) {
            renewals.incrementAndGet();
            renewed.addAll(requestIds);
            spend.renewAll(requestIds);
        }

        @Override
        public void charge(String keyId, String customerId, BigDecimal costUsd) {
            spend.charge(keyId, customerId, costUsd);
        }

        @Override
        public BigDecimal spentThisMonth(String keyId, String customerId) {
            return spend.spentThisMonth(keyId, customerId);
        }
    }

    Provider provider = answers();
    Integer concurrencyLimit;
    int providerCallsAtOnce = 10_000;
    CacheDecision cached = new CacheDecision.Miss();
    PiiPolicyLookupPort pii = keyId -> PiiPolicy.OFF;
    PayloadLimitsPort payloadLimits = PayloadLimitsPort.NONE;
    CostModelPort costs = (name, model) -> Optional.of(new ModelPricing(name, model, new BigDecimal("1"), new BigDecimal("1")));
    RequestLogPort logWriter = entry -> { };
    MetricsPort metrics = mock(MetricsPort.class);
    UpstreamTimeouts limits = UpstreamTimeouts.DEFAULTS;
    RetryRules retries = new RetryRules(new RetryBackoff(0, 0), 0);
    Scheduler scheduler = Schedulers.fromExecutorService(Executors.newVirtualThreadPerTaskExecutor());
    Optional<ChatCompletionUseCase> chatUseCase = Optional.empty();
    java.util.function.UnaryOperator<ChatStreamUseCase> streamUseCase = router -> router;
    com.aether.gateway.core.domain.injection.InjectionMode toolScreening = com.aether.gateway.core.domain.injection.InjectionMode.OFF;
    String messages = "{\"role\":\"user\",\"content\":\"mail me at jane@example.com\"}";
    final Ledger quota = new Ledger();
    final Spend spend = new Spend();
    final List<RequestLogEntry> requestLog = new CopyOnWriteArrayList<>();

    private Controllers controllers;

    record Controllers(ChatCompletionController chat, AnthropicMessagesController messages, ResponsesController responses,
                       EmbeddingsController embeddings) {
    }

    Controllers controllers() {
        if (controllers == null) {
            controllers = build();
        }
        return controllers;
    }

    private Controllers build() {
        Map<String, RouteConfig> routes = Map.of("smart", new RouteConfig("smart", List.of(new ChainMember("only", "m", null)),
                new RouteCacheConfig(true, OptionalDouble.of(0.95), Duration.ofMinutes(5), true)));
        RoutingSource routing = new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.ofNullable(routes.get(alias));
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String name) {
                return Optional.of(provider);
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return routes;
            }
        };
        ApiKeyLookupPort keys = mock(ApiKeyLookupPort.class);
        when(keys.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, concurrencyLimit, MONTHLY_TOKENS)));
        CachePort cache = mock(CachePort.class);
        when(cache.lookup(anyString(), any(), any(), anyBoolean())).thenAnswer(lookup -> cached);
        InMemoryCustomerBudgetStore budgets = new InMemoryCustomerBudgetStore();
        budgets.save(KEY_ID, new CustomerBudgets(new BigDecimal("1000"), Map.of()));
        RequestLogPort log = entry -> {
            logWriter.log(entry);
            requestLog.add(entry);
        };

        ResilientRouter router = new ResilientRouter(routing, CircuitBreakerRegistry.ofDefaults(), roomForAll(), retries, limits, null);
        ChatStreamUseCase streams = streamUseCase.apply(router);
        var chat = new ChatCompletionController(chatUseCase.orElse(router), streams, keys, quota, mock(IpRateLimitPort.class),
                new TokenEstimator(12), cache, routing, metrics, log, costs, mock(PromptRegistryPort.class), keyId -> pii.policyFor(keyId),
                new ChatCompletionDtoMapper(), scheduler, false, 0.94, TestSessionGates.unguarded(),
                com.aether.gateway.core.port.GenAiTelemetryPort.NOOP, com.aether.gateway.core.port.AuditExportPort.NOOP, payloadLimits);
        chat.setToolResultScreening(keyId -> toolScreening, new com.aether.gateway.core.domain.injection.HeuristicInjectionDetector());
        chat.setCustomerBudgetStore(budgets);
        chat.setCustomerSpend(spend);
        var admission = new RequestAdmission(keys, quota, mock(IpRateLimitPort.class), false);
        admission.setCustomerBudgetStore(budgets);
        admission.setCustomerSpend(spend);
        var embeddings = new EmbeddingsController(
                new ResilientEmbeddingRouter(routing, CircuitBreakerRegistry.ofDefaults(), roomForAll(), retries, limits, null),
                admission, keyId -> pii.policyFor(keyId), metrics, log, costs, scheduler, operation -> { });
        embeddings.setPolicies(com.aether.gateway.core.port.PolicyPort.NONE, routing);
        var messages = new AnthropicMessagesController(chat, keys, quota, request -> Optional.empty(), new ChatCompletionDtoMapper(), false);
        return new Controllers(chat, messages, new ResponsesController(chat), embeddings);
    }

    private BulkheadRegistry roomForAll() {
        return BulkheadRegistry.of(io.github.resilience4j.bulkhead.BulkheadConfig.custom().maxConcurrentCalls(providerCallsAtOnce).maxWaitDuration(Duration.ZERO).build());
    }

    Mono<ResponseEntity<Object>> response(Endpoint endpoint) {
        return response(endpoint, "smart", "", Map.of());
    }

    /** The endpoint's answer to one message on {@code model}; {@code more} is added to the JSON body. */
    Mono<ResponseEntity<Object>> response(Endpoint endpoint, String model, String more, Map<String, String> headers) {
        var builder = MockServerHttpRequest.post("/").header("X-Aether-Customer-Id", "acme");
        headers.forEach(builder::header);
        var http = builder.build();
        String bearer = "Bearer " + RAW_KEY;
        JsonMapper json = JsonMapper.builder().propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.SNAKE_CASE)
                .disable(tools.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
        Controllers on = controllers();
        String chatBody = "{\"model\":\"" + model + "\",\"stream\":" + endpoint.streamed
                + ",\"max_tokens\":100,\"messages\":[" + messages + "]" + more + "}";
        return switch (endpoint) {
            case CHAT, CHAT_STREAMED -> on.chat().complete(bearer, null, null, null, null, null,
                    json.readValue(chatBody, ChatCompletionRequestDto.class), http);
            case MESSAGES, MESSAGES_STREAMED -> on.messages().messages(null, bearer, null, null, null, null, json.readTree(chatBody), http);
            case RESPONSES, RESPONSES_STREAMED -> on.responses().responses(bearer, null, null, null, null, json.readTree(
                    "{\"model\":\"" + model + "\",\"stream\":" + endpoint.streamed
                            + ",\"input\":\"mail me at jane@example.com\"" + more + "}"), http);
            case EMBEDDINGS -> on.embeddings().embed(bearer, json.readValue(
                    "{\"model\":\"" + model + "\",\"input\":\"mail me at jane@example.com\"}", EmbeddingsRequestDto.class), http);
        };
    }

    /** The whole exchange as a server makes it: the answer, and then its body when that is a stream. */
    static Flux<Object> read(Mono<ResponseEntity<Object>> response) {
        return response.flatMapMany(answer -> answer.getBody() instanceof Flux<?> events ? events.cast(Object.class) : Flux.just(answer));
    }

    /** Every call the quota and the customer budget were asked for this request, in order, once {@code count} have come. */
    void awaitCalls(int quotaCalls, int budgetCalls) {
        eventually("the reservation is settled: " + quota.calls + spend.calls,
                () -> quota.calls.size() >= quotaCalls && spend.calls.size() >= budgetCalls);
    }

    static void eventually(String what, BooleanSupplier holds) {
        eventuallyFor(Duration.ZERO, what, holds);
    }

    /** Waits until {@code holds} has been true for {@code longEnough} without a break. */
    static void eventuallyFor(Duration longEnough, String what, BooleanSupplier holds) {
        long deadline = System.nanoTime() + SOON.toNanos();
        long since = System.nanoTime();
        while (System.nanoTime() < deadline) {
            if (!holds.getAsBoolean()) {
                since = System.nanoTime();
            } else if (System.nanoTime() - since >= longEnough.toNanos()) {
                return;
            }
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
        throw new AssertionError("Not in " + SOON + ": " + what);
    }

    static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(SOON.toSeconds(), java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
