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
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RequestMetrics;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.experiment.ShadowPolicy;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.observability.CostModelRepository;
import com.aether.gateway.observability.CostModelYamlParser;
import com.aether.gateway.observability.inmemory.InMemoryShadowRecordStore;
import com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore;
import com.aether.gateway.quota.inmemory.InMemoryCustomerSpend;
import com.aether.gateway.router.resilience.ResilientEmbeddingRouter;
import com.aether.gateway.router.resilience.ResilientRouter;
import com.aether.gateway.router.routing.RoutingSource;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A request is priced by the model that answered it. The route here lists
 * one provider twice, its cheap model first, so the provider's name alone
 * does not say which price applies: only the attempt that produced the
 * answer does. The gateway's own router does the routing.
 */
class ServingModelPriceTest {

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000200";
    /** 100,000 tokens in and as many out: 0.2 dollars on "cheap", 2 on "strong". */
    private static final Usage USED = Usage.of(100_000, 100_000);
    private static final String PRICES = """
            models:
              - { provider: twice, model: cheap, inputPricePerMillion: 1, outputPricePerMillion: 1 }
              - { provider: twice, model: strong, inputPricePerMillion: 10, outputPricePerMillion: 10 }
            """;

    private final MetricsPort metrics = mock(MetricsPort.class);
    private final RequestLogPort requestLog = mock(RequestLogPort.class);
    private final CachePort cache = mock(CachePort.class);
    private final InMemoryShadowRecordStore shadows = new InMemoryShadowRecordStore(10);
    private final InMemoryCustomerSpend spend = new InMemoryCustomerSpend();

    @TempDir
    Path dir;

    /** One provider, some of whose models are down. */
    private record Provider(Set<String> down) implements ProviderAdapter {

        @Override
        public String providerName() {
            return "twice";
        }

        private ProviderResponse.ProviderError unavailable() {
            return new ProviderResponse.ProviderError("provider_error", "down", 503, true);
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return down.contains(request.model()) ? unavailable() : new ProviderResponse.Completion(new ChatCompletionResponse(
                    "r1", "chat.completion", 1L, "a-dated-snapshot",
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "no"), "stop")), USED));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            return JdkFlowAdapter.publisherToFlowPublisher(down.contains(request.model())
                    ? Flux.error(new ProviderStreamException(503, "provider_error", "down", true))
                    : Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", false),
                            new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop", USED)));
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            return down.contains(request.model())
                    ? new EmbeddingOutcome.Failure(unavailable())
                    : new EmbeddingOutcome.Success(new EmbeddingResponse("a-dated-snapshot", List.of(new Embedding(0, List.of(0.1f))), 100_000));
        }
    }

    private static final List<ChainMember> CHEAP_THEN_STRONG =
            List.of(new ChainMember("twice", "cheap", null), new ChainMember("twice", "strong", null));

    private static final Map<String, RouteConfig> ROUTES = Map.of(
            "chat", new RouteConfig("chat", CHEAP_THEN_STRONG),
            "cheap", new RouteConfig("cheap", CHEAP_THEN_STRONG),
            "judge", new RouteConfig("judge", CHEAP_THEN_STRONG),
            "single", new RouteConfig("single", List.of(new ChainMember("twice", "strong", null))),
            "verified", new RouteConfig("verified", CHEAP_THEN_STRONG, new RouteCacheConfig(true, OptionalDouble.empty(),
                    Duration.ofHours(1), true, false, Optional.of(new RouteCacheConfig.Verify("judge", Duration.ofSeconds(5))))),
            "shadowed", new RouteConfig("shadowed", CHEAP_THEN_STRONG)
                    .withShadow(Optional.of(new ShadowPolicy("chat", 100, new BigDecimal("100"), Optional.empty()))));

    private RoutingSource routing(Set<String> down) {
        return new RoutingSource() {
            @Override
            public Optional<RouteConfig> routeFor(String alias) {
                return Optional.ofNullable(ROUTES.get(alias));
            }

            @Override
            public Optional<ProviderAdapter> adapterFor(String providerName) {
                return Optional.of(new Provider(down));
            }

            @Override
            public Map<String, RouteConfig> allRoutes() {
                return ROUTES;
            }
        };
    }

    private WebTestClient gateway(String prices, Set<String> down, CacheDecision cached) throws IOException {
        var costs = new CostModelRepository(Files.writeString(dir.resolve("cost-model.yaml"), prices), new CostModelYamlParser());
        RoutingSource routing = routing(down);
        ApiKeyLookupPort keys = mock(ApiKeyLookupPort.class);
        when(keys.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        QuotaPort quota = mock(QuotaPort.class);
        when(quota.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        when(cache.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(cached);
        InMemoryCustomerBudgetStore budgets = new InMemoryCustomerBudgetStore();
        budgets.save(KEY_ID, new CustomerBudgets(new BigDecimal("1000"), Map.of()));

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

    private WebTestClient gatewayWhere(String... down) throws IOException {
        return gateway(PRICES, Set.of(down), new CacheDecision.Miss());
    }

    private static WebTestClient.ResponseSpec ask(WebTestClient client, String route, boolean stream) {
        return client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY).header("X-Aether-Customer-Id", "acme")
                .bodyValue(new ChatCompletionRequestDto(route, List.of(new ChatMessageDto("user", "hi")), stream, null, null, null))
                .exchange();
    }

    private static WebTestClient.ResponseSpec embed(WebTestClient client, String route) {
        return client.post().uri("/v1/embeddings").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY).header("X-Aether-Customer-Id", "acme")
                .bodyValue("{\"model\": \"" + route + "\", \"input\": \"hello\"}").exchange();
    }

    private List<RequestLogEntry> logged() {
        var entries = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLog, atLeastOnce()).log(entries.capture());
        return entries.getAllValues();
    }

    private void assertRecordedEverywhere(String model, String usd) {
        assertThat(logged()).singleElement().satisfies(entry -> {
            assertThat(entry.costUsd()).isEqualByComparingTo(usd);
            assertThat(entry.model()).isEqualTo(model);
        });
        var recorded = ArgumentCaptor.forClass(RequestMetrics.class);
        verify(metrics).recordRequest(recorded.capture());
        assertThat(recorded.getValue().costUsd()).isEqualTo(Double.parseDouble(usd));
        assertThat(recorded.getValue().model()).isEqualTo(model);
        assertThat(spend.spentThisMonth(KEY_ID, "acme")).isEqualByComparingTo(usd);
    }

    @ParameterizedTest
    @CsvSource({"cheap, strong, 2", "strong, cheap, 0.2"})
    void anAnswerIsPricedByTheModelThatGaveIt(String down, String serving, String usd) throws IOException {
        String header = ask(gatewayWhere(down), "chat", false).expectStatus().isOk()
                .returnResult(String.class).getResponseHeaders().getFirst("X-Aether-Cost-USD");

        assertThat(new BigDecimal(header)).isEqualByComparingTo(usd);
        assertRecordedEverywhere(serving, usd);
    }

    @ParameterizedTest
    @CsvSource({"cheap, strong, 2", "strong, cheap, 0.2"})
    void aStreamIsPricedByTheModelThatGaveItAndNamesItOnItsChunks(String down, String serving, String usd) throws IOException {
        String body = String.join("\n", ask(gatewayWhere(down), "chat", true).expectStatus().isOk()
                .returnResult(String.class).getResponseBody().collectList().block(Duration.ofSeconds(10)));

        assertThat(body).contains("\"model\":\"" + serving + "\"").doesNotContain("\"model\":\"" + down + "\"");
        assertRecordedEverywhere(serving, usd);
    }

    @ParameterizedTest
    @CsvSource({"cheap, strong, 1", "strong, cheap, 0.1"})
    void anEmbeddingIsPricedByTheModelThatGaveIt(String down, String serving, String usd) throws IOException {
        embed(gatewayWhere(down), "chat").expectStatus().isOk();

        assertRecordedEverywhere(serving, usd);
    }

    @Test
    void theJudgeOfANearMatchIsPricedByTheModelThatJudged() throws IOException {
        String cached = new ChatCompletionDtoMapper().toJson(new ChatCompletionDtoMapper().toDto(new ChatCompletionResponse("c", "chat.completion",
                1L, "m", List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Paris"), "stop")), USED)));

        ask(gateway(PRICES, Set.of("cheap"), new CacheDecision.SemanticHit("e1", cached, 0.95)), "verified", false).expectStatus().isOk();

        assertThat(logged()).filteredOn(entry -> entry.routeAlias().equals("judge")).singleElement().satisfies(entry -> {
            assertThat(entry.costUsd()).isEqualByComparingTo("2");
            assertThat(entry.model()).isEqualTo("strong");
        });
    }

    @Test
    void aShadowCallIsPricedByTheModelThatAnsweredIt() throws IOException {
        ask(gatewayWhere("cheap"), "shadowed", false).expectStatus().isOk();

        assertThat(shadows.recent("shadowed", 10)).singleElement()
                .satisfies(record -> assertThat(record.costUsd()).isEqualByComparingTo("2"));
    }

    /** No attempt produced a hit. What it saved is what asking the route again would cost, so its first model's price. */
    @Test
    void aCacheHitCostsNothingAndSavesThePriceOfTheRoutesFirstModel() throws IOException {
        String cached = new ChatCompletionDtoMapper().toJson(new ChatCompletionDtoMapper().toDto(new ChatCompletionResponse("c", "chat.completion",
                1L, "strong", List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), USED)));

        ask(gateway(PRICES, Set.of("cheap"), new CacheDecision.ExactHit("e1", cached)), "verified", false).expectStatus().isOk();

        assertThat(logged()).singleElement().satisfies(entry -> {
            assertThat(entry.costUsd()).isZero();
            assertThat(entry.savedUsd()).isEqualByComparingTo("0.2");
        });
        assertThat(spend.spentThisMonth(KEY_ID, "acme")).isZero();
    }

    @ParameterizedTest
    @CsvSource({"cheap, strong", "strong, cheap"})
    void anEntryForTheRoutesAliasStillPricesWhateverModelServesIt(String down, String serving) throws IOException {
        String prices = """
                models:
                  - { provider: twice, model: chat, inputPricePerMillion: 1, outputPricePerMillion: 1 }
                """;

        ask(gateway(prices, Set.of(down), new CacheDecision.Miss()), "chat", false).expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Cost-Unpriced");

        assertRecordedEverywhere(serving, "0.2");
    }

    /** The alias "cheap" is also the name of the route's first model, so its entry is that model's price and no other's. */
    @Test
    void anAliasThatNamesAnotherModelOfTheRouteDoesNotPriceTheOneThatServed() throws IOException {
        WebTestClient gateway = gateway("""
                models:
                  - { provider: "*", model: cheap, inputPricePerMillion: 1, outputPricePerMillion: 1 }
                """, Set.of("cheap"), new CacheDecision.Miss());

        ask(gateway, "cheap", false).expectStatus().isOk().expectHeader().valueEquals("X-Aether-Cost-Unpriced", "true");
        embed(gateway, "cheap").expectStatus().isOk();

        assertThat(logged()).hasSize(2).allSatisfy(entry -> assertThat(entry.costUsd()).isZero());
        verify(metrics).unpricedRequest("twice", "strong");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"inputPricePerMillion: 10", "outputPricePerMillion: 10", "inputPricePerMillion: -10, outputPricePerMillion: 10"})
    void anAnswerPricedWithAnEntryThatCannotBeUsedIsUnpricedNotFree(String prices) throws IOException {
        WebTestClient gateway = gateway("""
                models:
                  - { provider: twice, model: strong, %s }
                  - { provider: "*", model: strong, inputPricePerMillion: 1, outputPricePerMillion: 1 }
                  - { provider: twice, model: single, inputPricePerMillion: 1, outputPricePerMillion: 1 }
                """.formatted(prices), Set.of(), new CacheDecision.Miss());

        ask(gateway, "single", false).expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cost-USD", "0")
                .expectHeader().valueEquals("X-Aether-Cost-Unpriced", "true");

        embed(gateway, "single").expectStatus().isOk().expectHeader().valueEquals("X-Aether-Cost-USD", "0");
        verify(metrics).unpricedRequest("twice", "strong");
        assertThat(spend.spentThisMonth(KEY_ID, "acme")).isZero();
    }
}
