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
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RequestMetrics;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.canary.CanaryMode;
import com.aether.gateway.core.domain.experiment.ShadowPolicy;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.observability.inmemory.InMemoryShadowRecordStore;
import com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore;
import com.aether.gateway.quota.inmemory.InMemoryCustomerSpend;
import com.aether.gateway.router.resilience.ResilientEmbeddingRouter;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Tokens and cost go to the provider and model that used them, whatever
 * their place in the route: a provider that asked for a wait is called
 * after the others, and a route may name one provider twice. The
 * gateway's own router does the routing.
 */
class WhoIsChargedForAnAnswerTest {

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000194";
    private static final String SONNET = "claude-sonnet-4-5";
    private static final String MINI = "gpt-4o-mini";
    private static final Usage USED = Usage.of(1000, 2000);

    private static final Map<String, ModelPricing> PRICES = Map.of(
            "anthropic-main/" + SONNET, new ModelPricing("anthropic-main", SONNET, new BigDecimal("3"), new BigDecimal("15")),
            "openai/" + MINI, new ModelPricing("openai", MINI, new BigDecimal("0.15"), new BigDecimal("0.60")),
            "twice/cheap", new ModelPricing("twice", "cheap", new BigDecimal("1"), new BigDecimal("1")),
            "twice/strong", new ModelPricing("twice", "strong", new BigDecimal("10"), new BigDecimal("10")));

    private static final UpstreamFailure DOWN = UpstreamFailure.httpStatus(500, "down");
    private static final UpstreamFailure BUSY = UpstreamFailure.httpStatus(429, "busy").withRetryAfter(Optional.of(Duration.ofMinutes(5)));
    private static final UpstreamFailure BLOCKED = UpstreamFailure.contentFiltered(Optional.of("violence")).withUsage(Optional.of(USED));

    /** What each model does, call by call; once that is used up it answers. */
    private final Map<String, Deque<UpstreamFailure>> failures = new HashMap<>();
    private final RequestLogPort requestLog = mock(RequestLogPort.class);
    private final MetricsPort metrics = mock(MetricsPort.class);
    private final InMemoryCustomerSpend spend = new InMemoryCustomerSpend();
    private final InMemoryShadowRecordStore shadows = new InMemoryShadowRecordStore(10);

    private final class Provider implements ProviderAdapter {
        private final String name;

        private Provider(String name) {
            this.name = name;
        }

        private Optional<UpstreamFailure> failureOf(String model) {
            return Optional.ofNullable(failures.get(model)).map(Deque::poll);
        }

        @Override
        public String providerName() {
            return name;
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return failureOf(request.model()).<ProviderResponse>map(UpstreamFailure::asProviderError)
                    .orElseGet(() -> new ProviderResponse.Completion(new ChatCompletionResponse("r1", "chat.completion", 1L, "a-dated-snapshot",
                            List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", answerTo(request)), "stop")), USED)));
        }

        /** Repeats a system prompt, and with it the gateway's canary; says no to anything else. */
        private static String answerTo(ChatCompletionRequest request) {
            ChatMessage first = request.messages().getFirst();
            return first.role().equals("system") ? first.content() : "no";
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(failureOf(request.model())
                    .map(failure -> Flux.<ProviderResponse.StreamChunk>error(failure.asStreamException()))
                    .orElseGet(() -> Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", false),
                            new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop", USED))));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return failureOf(request.model()).<EmbeddingOutcome>map(UpstreamFailure::asEmbeddingFailure).orElseGet(() ->
                    new EmbeddingOutcome.Success(new EmbeddingResponse("a-dated-snapshot", List.of(new Embedding(0, List.of(0.1f))), 1000)));
        }
    }

    private static final List<ChainMember> TWO_PROVIDERS =
            List.of(new ChainMember("anthropic-main", SONNET, null), new ChainMember("openai", MINI, null));
    private static final List<ChainMember> ONE_PROVIDER_TWICE =
            List.of(new ChainMember("twice", "cheap", null), new ChainMember("twice", "strong", null));

    private static RouteConfig verifiedBy(String alias, String judge) {
        return new RouteConfig(alias, TWO_PROVIDERS, new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofHours(1), true, false,
                Optional.of(new RouteCacheConfig.Verify(judge, Duration.ofSeconds(5)))));
    }

    private static final Map<String, RouteConfig> ROUTES = Map.of(
            "chat", new RouteConfig("chat", TWO_PROVIDERS),
            "twice", new RouteConfig("twice", ONE_PROVIDER_TWICE),
            "withholds-a-leak", new RouteConfig("withholds-a-leak", ONE_PROVIDER_TWICE).withCanary(CanaryMode.BLOCK),
            "marks-a-leak", new RouteConfig("marks-a-leak", ONE_PROVIDER_TWICE).withCanary(CanaryMode.FLAG),
            "judged", verifiedBy("judged", "chat"),
            "judged-twice", verifiedBy("judged-twice", "twice"),
            "shadowed", new RouteConfig("shadowed", TWO_PROVIDERS)
                    .withShadow(Optional.of(new ShadowPolicy("twice", 100, new BigDecimal("100"), Optional.empty()))));

    private final RoutingSource routing = new RoutingSource() {
        @Override
        public Optional<RouteConfig> routeFor(String alias) {
            return Optional.ofNullable(ROUTES.get(alias));
        }

        @Override
        public Optional<ProviderAdapter> adapterFor(String providerName) {
            return Optional.of(new Provider(providerName));
        }

        @Override
        public Map<String, RouteConfig> allRoutes() {
            return ROUTES;
        }
    };

    private void does(String model, UpstreamFailure... inTurn) {
        failures.put(model, new ArrayDeque<>(Arrays.asList(inTurn)));
    }

    private WebTestClient gateway(CacheDecision cached) {
        ApiKeyLookupPort keys = mock(ApiKeyLookupPort.class);
        when(keys.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        QuotaPort quota = mock(QuotaPort.class);
        when(quota.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        CachePort cache = mock(CachePort.class);
        when(cache.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(cache.lookup(anyString(), org.mockito.ArgumentMatchers.argThat(request -> request != null && request.model().startsWith("judged")),
                any(), anyBoolean())).thenReturn(cached);
        InMemoryCustomerBudgetStore budgets = new InMemoryCustomerBudgetStore();
        budgets.save(KEY_ID, new CustomerBudgets(new BigDecimal("1000"), Map.of()));
        CostModelPort costs = (provider, model) -> Optional.ofNullable(PRICES.get(provider + "/" + model));

        ResilientRouter router = new ResilientRouter(routing, CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(),
                new RetryBackoff(0, 0), 0, Duration.ofSeconds(10), null);
        var chat = new ChatCompletionController(router, router, keys, quota, mock(IpRateLimitPort.class), new TokenEstimator(12), cache,
                routing, metrics, requestLog, costs, mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, new ChatCompletionDtoMapper(), Schedulers.immediate(),
                false, 0.94, TestSessionGates.unguarded());
        chat.setCustomerBudgetStore(budgets);
        chat.setCustomerSpend(spend);
        chat.setShadowMirroring(shadows, Runnable::run, Clock.systemUTC());

        var admission = new RequestAdmission(keys, quota, mock(IpRateLimitPort.class), false);
        admission.setCustomerBudgetStore(budgets);
        admission.setCustomerSpend(spend);
        var embeddings = new EmbeddingsController(
                new ResilientEmbeddingRouter(routing, CircuitBreakerRegistry.ofDefaults(), BulkheadRegistry.ofDefaults(),
                        new RetryBackoff(0, 0), 0, Duration.ofSeconds(10), null),
                admission, keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, metrics, requestLog, costs, Schedulers.immediate(),
                operation -> { });
        embeddings.setPolicies(com.aether.gateway.core.port.PolicyPort.NONE, routing);
        return WebTestClient.bindToController(chat, embeddings).configureClient().responseTimeout(Duration.ofSeconds(10)).build();
    }

    private WebTestClient gateway() {
        return gateway(new CacheDecision.Miss());
    }

    private static CacheDecision nearMatch() {
        var mapper = new ChatCompletionDtoMapper();
        return new CacheDecision.SemanticHit("e1", mapper.toJson(mapper.toDto(new ChatCompletionResponse("c", "chat.completion", 1L, "m",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Paris"), "stop")), USED))), 0.95);
    }

    private static int ask(WebTestClient client, String route, boolean stream) {
        var answer = client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY).header("X-Aether-Customer-Id", "acme")
                .bodyValue(new ChatCompletionRequestDto(route, List.of(new ChatMessageDto("user", "hi")), stream, null, null, null))
                .exchange().returnResult(String.class);
        answer.getResponseBody().collectList().block(Duration.ofSeconds(10));
        return answer.getStatus().value();
    }

    private static int embed(WebTestClient client, String route) {
        return client.post().uri("/v1/embeddings").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY).header("X-Aether-Customer-Id", "acme")
                .bodyValue("{\"model\": \"" + route + "\", \"input\": \"hello\"}").exchange()
                .returnResult(String.class).getStatus().value();
    }

    /** After this request the first provider of the route is called last, and nothing has been spent yet that the test looks at. */
    private BigDecimal afterTheFirstProviderAskedForAWait(Runnable request) {
        request.run();
        clearInvocations(requestLog, metrics);
        return spend.spentThisMonth(KEY_ID, "acme");
    }

    private RequestLogEntry loggedOn(String route) {
        var entries = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLog, atLeastOnce()).log(entries.capture());
        return entries.getAllValues().stream().filter(entry -> entry.routeAlias().equals(route)).reduce((one, other) -> {
            throw new AssertionError("logged twice on " + route);
        }).orElseThrow();
    }

    private void assertCharged(String route, String provider, String model, Usage usage, String usd, BigDecimal spentBefore) {
        RequestLogEntry entry = loggedOn(route);
        assertThat(entry.provider()).isEqualTo(provider);
        assertThat(entry.model()).isEqualTo(model);
        assertThat(entry.inputTokens()).isEqualTo(usage.promptTokens());
        assertThat(entry.outputTokens()).isEqualTo(usage.completionTokens());
        assertThat(entry.costUsd()).isEqualByComparingTo(usd);
        assertThat(spend.spentThisMonth(KEY_ID, "acme").subtract(spentBefore)).isEqualByComparingTo(usd);
        var recorded = ArgumentCaptor.forClass(RequestMetrics.class);
        verify(metrics, atLeastOnce()).recordRequest(recorded.capture());
        assertThat(recorded.getAllValues()).filteredOn(request -> request.routeAlias().equals(route)).singleElement().satisfies(request -> {
            assertThat(request.provider()).isEqualTo(provider);
            assertThat(request.model()).isEqualTo(model);
            assertThat(request.costUsd()).isEqualTo(Double.parseDouble(usd));
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aBlockedAnswerIsChargedToTheProviderThatBlockedItAlthoughItWasCalledLast(boolean stream) {
        does(SONNET, BUSY, BLOCKED);
        WebTestClient gateway = gateway();
        BigDecimal before = afterTheFirstProviderAskedForAWait(() -> ask(gateway, "chat", stream));
        does(MINI, DOWN);

        assertThat(ask(gateway, "chat", stream)).isEqualTo(400);

        assertCharged("chat", "anthropic-main", SONNET, USED, "0.033", before);
        assertThat(loggedOn("chat").errorCode()).isEqualTo("content_filtered");
        assertThat(loggedOn("chat").failoverChain()).containsExactly("openai", "anthropic-main");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aBlockedAnswerIsChargedAtThePriceOfTheModelThatBlockedIt(boolean stream) {
        does("cheap", DOWN);
        does("strong", BLOCKED);

        ask(gateway(), "twice", stream);

        assertCharged("twice", "twice", "strong", USED, "0.03", BigDecimal.ZERO);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anAnswerIsChargedToTheProviderThatGaveItAlthoughItWasCalledLast(boolean stream) {
        does(SONNET, BUSY);
        WebTestClient gateway = gateway();
        BigDecimal before = afterTheFirstProviderAskedForAWait(() -> ask(gateway, "chat", stream));
        does(MINI, DOWN);

        assertThat(ask(gateway, "chat", stream)).isEqualTo(200);

        assertCharged("chat", "anthropic-main", SONNET, USED, "0.033", before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void anAnswerIsChargedAtThePriceOfTheModelThatGaveIt(boolean stream) {
        does("cheap", DOWN);

        assertThat(ask(gateway(), "twice", stream)).isEqualTo(200);

        assertCharged("twice", "twice", "strong", USED, "0.03", BigDecimal.ZERO);
    }

    @Test
    void embeddingsAreChargedToTheProviderAndModelThatGaveThem() {
        does(SONNET, BUSY);
        WebTestClient gateway = gateway();
        BigDecimal before = afterTheFirstProviderAskedForAWait(() -> embed(gateway, "chat"));
        does(MINI, DOWN);
        does("cheap", DOWN);

        assertThat(embed(gateway, "chat")).isEqualTo(200);
        assertCharged("chat", "anthropic-main", SONNET, Usage.of(1000, 0), "0.003", before);
        assertThat(embed(gateway, "twice")).isEqualTo(200);
        assertThat(loggedOn("twice").model()).isEqualTo("strong");
        assertThat(loggedOn("twice").costUsd()).isEqualByComparingTo("0.01");
    }

    @Test
    void aJudgesBlockedAnswerIsChargedToTheProviderThatBlockedItAlthoughItWasCalledLast() {
        does(SONNET, BUSY, BLOCKED);
        WebTestClient gateway = gateway(nearMatch());
        afterTheFirstProviderAskedForAWait(() -> ask(gateway, "chat", false));
        does(MINI, DOWN);

        ask(gateway, "judged", false);

        RequestLogEntry judge = loggedOn("chat");
        assertThat(judge.provider()).isEqualTo("anthropic-main");
        assertThat(judge.model()).isEqualTo(SONNET);
        assertThat(judge.costUsd()).isEqualByComparingTo("0.033");
        assertThat(judge.status()).isEqualTo("FAILED");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aJudgesAnswerIsChargedAtThePriceOfTheModelThatGaveOrBlockedIt(boolean blocked) {
        does("cheap", DOWN);
        does("strong", blocked ? new UpstreamFailure[] {BLOCKED} : new UpstreamFailure[0]);

        ask(gateway(nearMatch()), "judged-twice", false);

        assertThat(loggedOn("twice").model()).isEqualTo("strong");
        assertThat(loggedOn("twice").costUsd()).isEqualByComparingTo("0.03");
    }

    @ParameterizedTest
    @CsvSource({"withholds-a-leak, 502", "marks-a-leak, 200"})
    void anAnswerThatRevealedTheSystemPromptIsChargedAtThePriceOfTheModelThatGaveIt(String route, int status) {
        does("cheap", DOWN);

        assertThat(ask(gateway(), route, false)).isEqualTo(status);

        assertCharged(route, "twice", "strong", USED, "0.03", BigDecimal.ZERO);
    }

    @Test
    void aShadowCallIsChargedAtThePriceOfTheModelThatAnsweredIt() {
        does("cheap", DOWN);

        ask(gateway(), "shadowed", false);

        assertThat(shadows.recent("shadowed", 10)).singleElement()
                .satisfies(record -> assertThat(record.costUsd()).isEqualByComparingTo("0.03"));
    }
}
