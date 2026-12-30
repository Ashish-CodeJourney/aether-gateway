package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.GenAiOperation;
import com.aether.gateway.core.domain.GenerationOptions;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.routing.RoutingSource;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * One request has one number of attempts, wherever it is read: the
 * {@code X-Aether-Attempts} header, the request log, the telemetry, the
 * answer an application gets and the TestKit's record of the call.
 */
class AttemptCountSurfacesTest {

    private enum Does { SERVES, FAILS, REFUSES, ASKS_TO_WAIT, HAS_NO_CREDENTIALS, HAS_NO_EMBEDDINGS, IS_CANCELLED, NEVER_ANSWERS, THROWS_A_REFUSAL_FROM_THE_STREAM, THROWS_FROM_THE_STREAM }

    /** A provider that does the given things call by call, and {@code then} from there on. */
    private static final class Scripted implements ProviderAdapter {
        private final String name;
        private final Does then;
        private final Deque<Does> first;
        private final Set<RequestParameter> ignores;
        private final CountDownLatch neverAnswering = new CountDownLatch(1);

        private static void waitForever() {
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new java.util.concurrent.CancellationException();
            }
        }

        private Scripted(String name, Set<RequestParameter> ignores, Does then, Does... first) {
            this.name = name;
            this.ignores = ignores;
            this.then = then;
            this.first = new ArrayDeque<>(List.of(first));
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return request.options().seed() == null ? Set.of() : ignores;
        }

        private Does next() {
            Does does = first.isEmpty() ? then : first.poll();
            if (does == Does.IS_CANCELLED) {
                Thread.currentThread().interrupt();
                throw new java.util.concurrent.CancellationException();
            }
            if (does == Does.NEVER_ANSWERS) {
                neverAnswering.countDown();
            }
            return does;
        }

        private static Optional<UpstreamFailure> failureOf(Does does) {
            return switch (does) {
                case FAILS -> Optional.of(UpstreamFailure.from(new ProviderStreamException(503, "service_unavailable", "down", true)));
                case REFUSES -> Optional.of(UpstreamFailure.from(new ProviderStreamException(400, "provider_error", "bad", false)));
                case ASKS_TO_WAIT -> Optional.of(UpstreamFailure.from(
                        new ProviderStreamException(429, "rate_limited", "slow down", true, Optional.of(Duration.ofSeconds(2)))));
                case HAS_NO_CREDENTIALS -> Optional.of(UpstreamFailure.credentialsMissing("no key"));
                default -> Optional.empty();
            };
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            Does does = next();
            if (does == Does.NEVER_ANSWERS) {
                waitForever();
            }
            return failureOf(does).<ProviderResponse>map(UpstreamFailure::asProviderError)
                    .orElseGet(() -> new ProviderResponse.Completion(new ChatCompletionResponse("id", "chat.completion", 1L, request.model(),
                            List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), Usage.of(1, 1))));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            Does does = next();
            if (does == Does.THROWS_A_REFUSAL_FROM_THE_STREAM) {
                throw new ProviderStreamException(400, "provider_error", "bad", false);
            }
            if (does == Does.THROWS_FROM_THE_STREAM) {
                throw new IllegalStateException("broken adapter");
            }
            if (does == Does.NEVER_ANSWERS) {
                return JdkFlowAdapter.publisherToFlowPublisher(Flux.never());
            }
            Flux<ProviderResponse.StreamChunk> chunks = failureOf(does)
                    .map(failure -> Flux.<ProviderResponse.StreamChunk>error(failure.asStreamException()))
                    .orElseGet(() -> Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", true)));
            return JdkFlowAdapter.publisherToFlowPublisher(chunks);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            Does does = next();
            if (does == Does.NEVER_ANSWERS) {
                waitForever();
            }
            if (does == Does.HAS_NO_EMBEDDINGS) {
                return EmbeddingOutcome.unsupportedBy(name);
            }
            return failureOf(does).<EmbeddingOutcome>map(UpstreamFailure::asEmbeddingFailure)
                    .orElseGet(() -> new EmbeddingOutcome.Success(
                            new EmbeddingResponse(request.model(), List.of(new Embedding(0, List.of(0.1f))), 1)));
        }
    }

    private static Scripted primary(Does then, Does... first) {
        return new Scripted("primary", Set.of(), then, first);
    }

    private static Scripted fallback(Does then) {
        return new Scripted("fallback", Set.of(), then);
    }

    private static final Duration LONGER_THAN_ANY_LIMIT = Duration.ofMinutes(6);

    /** Answers, but later than a call that is not streamed or a stream's first chunk may take. A provider that timed out is not tried again. */
    private static MockLlm tooSlow() {
        return MockLlm.named("primary").alwaysReplies(Reply.text("late").after(LONGER_THAN_ANY_LIMIT));
    }

    private static AetherTestGateway gateway(ProviderAdapter primary, ProviderAdapter fallback) {
        return AetherTestGateway.builder().providers(primary, fallback).route("smart", "primary", "fallback").maxRetriesPerProvider(1).build();
    }

    private record Scenario(String name, java.util.function.Supplier<AetherTestGateway> gateway, Consumer<AetherTestGateway> before,
                            boolean strict, String model, int attempts, List<String> chain) {

        static Scenario of(String name, java.util.function.Supplier<AetherTestGateway> gateway, int attempts, String... chain) {
            return new Scenario(name, gateway, ready -> { }, false, "smart", attempts, List.of(chain));
        }

        Scenario after(Consumer<AetherTestGateway> step) {
            return new Scenario(name, gateway, step, strict, model, attempts, chain);
        }

        Scenario strictly() {
            return new Scenario(name, gateway, before, true, model, attempts, chain);
        }

        Scenario forModel(String other) {
            return new Scenario(name, gateway, before, strict, other, attempts, chain);
        }

        AetherTestGateway ready() {
            AetherTestGateway ready = gateway.get();
            before.accept(ready);
            return ready;
        }

        ChatCompletionRequest request(boolean stream) {
            ChatCompletionRequest request = new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hi")), stream);
            return strict ? request.withOptions(GenerationOptions.NONE.withSeed(7L).withStrict(true)) : request;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    static Stream<Scenario> chatScenarios() {
        Set<RequestParameter> seed = Set.of(RequestParameter.SEED);
        return Stream.of(
                Scenario.of("served first try", () -> gateway(primary(Does.SERVES), fallback(Does.SERVES)), 1, "primary"),
                Scenario.of("retried and served", () -> gateway(primary(Does.SERVES, Does.FAILS), fallback(Does.SERVES)), 2, "primary"),
                Scenario.of("failed over", () -> gateway(primary(Does.FAILS), fallback(Does.SERVES)), 3, "primary", "fallback"),
                Scenario.of("cut at its limit and failed over", () -> gateway(tooSlow(), fallback(Does.SERVES)), 2, "primary", "fallback"),
                Scenario.of("cut at its limit on every provider", () -> AetherTestGateway.builder()
                        .providers(tooSlow(), MockLlm.named("fallback").alwaysReplies(Reply.text("late").after(LONGER_THAN_ANY_LIMIT)))
                        .route("smart", "primary", "fallback").timeoutBudget(Duration.ofHours(1)).build(), 2, "primary", "fallback"),
                Scenario.of("came back after a wait", () -> gateway(primary(Does.SERVES, Does.ASKS_TO_WAIT), fallback(Does.SERVES)),
                        2, "primary", "fallback", "primary").after(ready -> ready.openCircuit("fallback")),
                Scenario.of("every provider failed", () -> gateway(primary(Does.FAILS), fallback(Does.FAILS)), 4, "primary", "fallback"),
                Scenario.of("terminal failure", () -> gateway(primary(Does.REFUSES), fallback(Does.SERVES)), 1, "primary"),
                Scenario.of("no credentials", () -> gateway(primary(Does.HAS_NO_CREDENTIALS), fallback(Does.SERVES)), 1, "primary", "fallback"),
                Scenario.of("circuit open", () -> gateway(primary(Does.SERVES), fallback(Does.SERVES)), 1, "primary", "fallback")
                        .after(ready -> ready.openCircuit("primary")),
                Scenario.of("every circuit open", () -> gateway(primary(Does.SERVES), fallback(Does.SERVES)), 0, "primary", "fallback")
                        .after(ready -> {
                            ready.openCircuit("primary");
                            ready.openCircuit("fallback");
                        }),
                Scenario.of("asked an earlier request to wait", () -> gateway(primary(Does.SERVES, Does.ASKS_TO_WAIT), fallback(Does.SERVES)),
                        1, "fallback").after(ready -> ready.chat("smart", "earlier")),
                Scenario.of("passed over by strict parameters",
                        () -> gateway(new Scripted("primary", seed, Does.SERVES), fallback(Does.SERVES)), 1, "fallback").strictly(),
                Scenario.of("refused by strict parameters",
                        () -> gateway(new Scripted("primary", seed, Does.SERVES), new Scripted("fallback", seed, Does.SERVES)), 0).strictly(),
                Scenario.of("unknown route", () -> gateway(primary(Does.SERVES), fallback(Does.SERVES)), 0).forModel("nowhere"));
    }

    static Stream<Scenario> embeddingScenarios() {
        return Stream.of(
                Scenario.of("served first try", () -> gateway(primary(Does.SERVES), fallback(Does.SERVES)), 1, "primary"),
                Scenario.of("retried and served", () -> gateway(primary(Does.SERVES, Does.FAILS), fallback(Does.SERVES)), 2, "primary"),
                Scenario.of("failed over", () -> gateway(primary(Does.FAILS), fallback(Does.SERVES)), 3, "primary", "fallback"),
                Scenario.of("every provider failed", () -> gateway(primary(Does.FAILS), fallback(Does.FAILS)), 4, "primary", "fallback"),
                Scenario.of("terminal failure", () -> gateway(primary(Does.REFUSES), fallback(Does.SERVES)), 1, "primary"),
                Scenario.of("no credentials", () -> gateway(primary(Does.HAS_NO_CREDENTIALS), fallback(Does.SERVES)), 1, "primary", "fallback"),
                Scenario.of("circuit open", () -> gateway(primary(Does.SERVES), fallback(Does.SERVES)), 1, "primary", "fallback")
                        .after(ready -> ready.openCircuit("primary")),
                Scenario.of("no embeddings API", () -> gateway(primary(Does.HAS_NO_EMBEDDINGS), fallback(Does.SERVES)), 1, "primary", "fallback"),
                Scenario.of("no embeddings API anywhere",
                        () -> gateway(primary(Does.HAS_NO_EMBEDDINGS), fallback(Does.HAS_NO_EMBEDDINGS)), 0, "primary", "fallback"),
                Scenario.of("unknown route", () -> gateway(primary(Does.SERVES), fallback(Does.SERVES)), 0).forModel("nowhere"));
    }

    private record Recorded(RequestLogPort requestLog, List<GenAiOperation> spans) {

        RequestLogEntry entry() {
            ArgumentCaptor<RequestLogEntry> entry = ArgumentCaptor.forClass(RequestLogEntry.class);
            verify(requestLog, org.mockito.Mockito.timeout(20_000)).log(entry.capture());
            return entry.getValue();
        }
    }

    private final RequestLogPort requestLog = mock(RequestLogPort.class);
    private final List<GenAiOperation> spans = new CopyOnWriteArrayList<>();
    private final CachePort cachePort = mock(CachePort.class);

    private Recorded recorded() {
        return new Recorded(requestLog, spans);
    }

    private WebTestClient chatClient(AetherTestGateway gateway, CacheDecision decision) {
        return WebTestClient.bindToController(chatController(gateway, decision, Schedulers.immediate())).build();
    }

    private ChatCompletionController chatController(AetherTestGateway gateway, CacheDecision decision, Scheduler scheduler) {
        IpRateLimitPort ipRateLimit = mock(IpRateLimitPort.class);
        when(ipRateLimit.tryConsume(anyString())).thenReturn(true);
        RoutingSource routing = mock(RoutingSource.class);
        when(routing.routeFor(anyString())).thenReturn(Optional.of(new RouteConfig("smart",
                List.of(new ChainMember("primary", "smart", 100), new ChainMember("fallback", "smart", null)),
                new RouteCacheConfig(true, OptionalDouble.of(0.95), Duration.ofMinutes(5), true))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(decision);
        GenAiTelemetryPort telemetry = spans::add;
        return new ChatCompletionController(
                gateway, gateway, mock(ApiKeyLookupPort.class), mock(QuotaPort.class), ipRateLimit, mock(TokenEstimator.class), cachePort,
                routing, mock(MetricsPort.class), requestLog, mock(CostModelPort.class), mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, new ChatCompletionDtoMapper(), scheduler, true, 0.94,
                TestSessionGates.unguarded(), telemetry);
    }

    private WebTestClient embeddingsClient(AetherTestGateway gateway) {
        return WebTestClient.bindToController(embeddingsController(gateway, Schedulers.immediate())).build();
    }

    private EmbeddingsController embeddingsController(AetherTestGateway gateway, Scheduler scheduler) {
        IpRateLimitPort ipRateLimit = mock(IpRateLimitPort.class);
        when(ipRateLimit.tryConsume(anyString())).thenReturn(true);
        return new EmbeddingsController(
                gateway, new RequestAdmission(mock(ApiKeyLookupPort.class), mock(QuotaPort.class), ipRateLimit, true),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, mock(MetricsPort.class), requestLog,
                mock(CostModelPort.class), scheduler, spans::add);
    }

    private static String chatBody(Scenario scenario, boolean stream) {
        return "{\"model\":\"" + scenario.model() + "\",\"stream\":" + stream + ",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]"
                + (scenario.strict() ? ",\"seed\":7" : "") + "}";
    }

    private void assertEverySurface(Scenario scenario, WebTestClient.ResponseSpec response, AetherTestGateway gateway) {
        String chain = String.join(",", scenario.chain());
        response.expectHeader().valueEquals("X-Aether-Attempts", String.valueOf(scenario.attempts()));
        if (scenario.chain().isEmpty()) {
            response.expectHeader().doesNotExist("X-Aether-Failover-Chain");
        } else {
            response.expectHeader().valueEquals("X-Aether-Failover-Chain", chain);
        }
        response.returnResult(String.class).getResponseBody().onErrorResume(broken -> Flux.empty()).blockLast(Duration.ofSeconds(5));

        RequestLogEntry entry = recorded().entry();
        assertThat(entry.attemptCount()).as("request log").isEqualTo(scenario.attempts());
        assertThat(entry.failoverChain()).as("request log").isEqualTo(scenario.chain());
        assertThat(spans).as("telemetry").singleElement().satisfies(span -> {
            assertThat(span.attemptCount()).isEqualTo(scenario.attempts());
            assertThat(span.failoverChain()).isEqualTo(scenario.chain());
        });
        assertThat(gateway.lastCall().upstreamAttempts()).as("TestKit").isEqualTo(scenario.attempts());
        assertThat(gateway.lastCall().failoverChain()).as("TestKit").isEqualTo(scenario.chain());
    }

    private void chatOverHttp(Scenario scenario, boolean stream) {
        AetherTestGateway gateway = scenario.ready();
        var request = chatClient(gateway, new CacheDecision.Miss()).post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON);
        if (scenario.strict()) {
            request.header("X-Aether-Strict-Parameters", "true");
        }
        assertEverySurface(scenario, request.bodyValue(chatBody(scenario, stream)).exchange(), gateway);
    }

    @ParameterizedTest
    @MethodSource("chatScenarios")
    void aChatCompletion(Scenario scenario) {
        chatOverHttp(scenario, false);
    }

    @ParameterizedTest
    @MethodSource("chatScenarios")
    void aStreamedChatCompletion(Scenario scenario) {
        chatOverHttp(scenario, true);
    }

    @ParameterizedTest
    @MethodSource("chatScenarios")
    void theAnswerAnApplicationGets(Scenario scenario) {
        ProviderResponse response = scenario.ready().complete(scenario.request(false));

        switch (response) {
            case ProviderResponse.Completion served -> {
                assertThat(served.upstreamAttempts()).isEqualTo(scenario.attempts());
                assertThat(served.failoverChain()).isEqualTo(scenario.chain());
            }
            case ProviderResponse.ProviderError failed -> {
                assertThat(failed.upstreamAttempts()).isEqualTo(scenario.attempts());
                assertThat(failed.failoverChain()).isEqualTo(scenario.chain());
            }
            case ProviderResponse.StreamChunk chunk -> throw new AssertionError(chunk);
        }

        Flow.Publisher<ProviderResponse.StreamChunk> stream = scenario.ready().stream(scenario.request(true));
        JdkFlowAdapter.flowPublisherToFlux(stream).onErrorResume(failure -> Flux.empty()).collectList().block(Duration.ofSeconds(5));
        StreamAttribution attribution = ((AttributedStream) stream).attribution().orElseThrow();
        assertThat(attribution.upstreamAttempts()).isEqualTo(scenario.attempts());
        assertThat(attribution.failoverChain()).isEqualTo(scenario.chain());
    }

    @ParameterizedTest
    @MethodSource("embeddingScenarios")
    void anEmbedding(Scenario scenario) {
        AetherTestGateway gateway = scenario.ready();

        var response = embeddingsClient(gateway).post().uri("/v1/embeddings").contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\":\"" + scenario.model() + "\",\"input\":\"hi\"}").exchange();

        response.expectHeader().valueEquals("X-Aether-Attempts", String.valueOf(scenario.attempts()));
        RequestLogEntry entry = recorded().entry();
        assertThat(entry.attemptCount()).as("request log").isEqualTo(scenario.attempts());
        assertThat(entry.failoverChain()).as("request log").isEqualTo(scenario.chain());
        assertThat(spans).as("telemetry").singleElement()
                .satisfies(span -> assertThat(span.attemptCount()).isEqualTo(scenario.attempts()));
        assertThat(gateway.lastCall().upstreamAttempts()).as("TestKit").isEqualTo(scenario.attempts());
        assertThat(gateway.lastCall().failoverChain()).as("TestKit").isEqualTo(scenario.chain());

        EmbeddingOutcome outcome = scenario.ready().embed(new EmbeddingRequest(scenario.model(), List.of("hi"), null));
        int answered = switch (outcome) {
            case EmbeddingOutcome.Success success -> success.upstreamAttempts();
            case EmbeddingOutcome.Failure failure -> failure.error().upstreamAttempts();
        };
        assertThat(answered).as("the answer").isEqualTo(scenario.attempts());
    }

    /** Only a stream: a call that is not streamed throws, and nothing answers or logs it. */
    @ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = Does.class, names = {"THROWS_A_REFUSAL_FROM_THE_STREAM", "THROWS_FROM_THE_STREAM"})
    void aStreamedFailoverToAnAdapterThatThrows(Does thrown) {
        Scenario scenario = Scenario.of("adapter throws", () -> gateway(primary(Does.FAILS), fallback(thrown)), 3, "primary", "fallback");

        chatOverHttp(scenario, true);
    }

    @Test
    void aCancelledChatCompletionCountsTheCallThatWasCancelled() {
        Scenario cancelled = Scenario.of("cancelled", () -> gateway(primary(Does.IS_CANCELLED), fallback(Does.SERVES)), 1, "primary");
        AetherTestGateway gateway = cancelled.ready();
        try {
            assertEverySurface(cancelled, chatClient(gateway, new CacheDecision.Miss()).post().uri("/v1/chat/completions")
                    .contentType(MediaType.APPLICATION_JSON).bodyValue(chatBody(cancelled, false)).exchange(), gateway);
        } finally {
            Thread.interrupted();
        }
    }

    private enum Call { CHAT, STREAMED_CHAT, EMBEDDINGS }

    static Stream<org.junit.jupiter.params.provider.Arguments> abandonedCalls() {
        return Stream.of(Call.values()).flatMap(call -> Stream.of(
                org.junit.jupiter.params.provider.Arguments.of(call, List.of(Does.NEVER_ANSWERS), 1, List.of("primary")),
                org.junit.jupiter.params.provider.Arguments.of(call, List.of(Does.FAILS, Does.NEVER_ANSWERS), 2, List.of("primary"))));
    }

    /** A client that goes away before any answer sees no header; the log, the telemetry and the TestKit still agree. */
    @ParameterizedTest
    @MethodSource("abandonedCalls")
    void aRequestItsClientAbandonedCountsTheCallThatWasCancelled(Call call, List<Does> primaryDoes, int attempts, List<String> chain) {
        Scripted primary = primary(Does.SERVES, primaryDoes.toArray(Does[]::new));
        AetherTestGateway gateway = gateway(primary, fallback(Does.SERVES));
        Scheduler scheduler = Schedulers.boundedElastic();
        var http = org.springframework.mock.http.server.reactive.MockServerHttpRequest.post("/").build();
        var dto = new ChatCompletionRequestDto("smart", List.of(new ChatMessageDto("user", "hi")), call == Call.STREAMED_CHAT, null, null, null);
        var client = (call == Call.EMBEDDINGS
                ? embeddingsController(gateway, scheduler).embed(null, tools.jackson.databind.json.JsonMapper.shared().readValue(
                        "{\"model\":\"smart\",\"input\":\"hi\"}", EmbeddingsRequestDto.class), http)
                : chatController(gateway, new CacheDecision.Miss(), scheduler).complete(null, null, null, null, null, null, dto, http)).subscribe();
        SettlementBench.await(primary.neverAnswering);

        client.dispose();

        ArgumentCaptor<RequestLogEntry> logged = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLog, org.mockito.Mockito.timeout(20_000)).log(logged.capture());
        assertThat(logged.getValue().status()).isEqualTo("CANCELLED");
        assertThat(logged.getValue().errorCode()).isEqualTo("request_cancelled");
        assertThat(logged.getValue().attemptCount()).isEqualTo(attempts);
        assertThat(logged.getValue().failoverChain()).isEqualTo(chain);
        SettlementBench.eventually("a span", () -> !spans.isEmpty());
        assertThat(spans).singleElement().satisfies(span -> assertThat(span.attemptCount()).isEqualTo(attempts));
        assertThat(gateway.lastCall().upstreamAttempts()).as("TestKit").isEqualTo(attempts);
        assertThat(gateway.lastCall().failoverChain()).as("TestKit").isEqualTo(chain);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void anAnswerFromTheCacheMadeNoAttempt(boolean stream) {
        Scenario cached = Scenario.of("cache hit", () -> gateway(primary(Does.SERVES), fallback(Does.SERVES)), 0);
        String body = """
                {"id":"c","object":"chat.completion","created":1,"model":"smart","choices":[{"index":0,
                "message":{"role":"assistant","content":"hi"},"finish_reason":"stop"}],
                "usage":{"prompt_tokens":1,"completion_tokens":1,"total_tokens":2}}
                """;

        var response = chatClient(cached.ready(), new CacheDecision.ExactHit("entry", body)).post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(chatBody(cached, stream)).exchange();

        response.expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Attempts", "0")
                .expectHeader().doesNotExist("X-Aether-Failover-Chain");
        response.returnResult(String.class).getResponseBody().blockLast(Duration.ofSeconds(5));
        assertThat(recorded().entry().attemptCount()).isZero();
        assertThat(spans).singleElement().satisfies(span -> assertThat(span.attemptCount()).isZero());
    }
}
