package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore;
import com.aether.gateway.quota.inmemory.InMemoryCustomerSpend;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.tiering.HeuristicTierClassifier;
import com.aether.gateway.core.domain.tiering.ModelTierClassifier;
import com.aether.gateway.core.domain.tiering.TierClassifier;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger;
import com.aether.gateway.core.domain.tiering.Tier;
import com.aether.gateway.core.domain.tiering.TierDecision;
import com.aether.gateway.core.domain.tiering.TierMode;
import com.aether.gateway.core.domain.tiering.TierPolicy;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerTieringTest {

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final ChatStreamUseCase chatStreamUseCase = mock(ChatStreamUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000001";

    private final TierSavingsLedger ledger = new TierSavingsLedger();
    private final com.aether.gateway.core.domain.anomaly.InMemorySpendHistory spendHistory =
            new com.aether.gateway.core.domain.anomaly.InMemorySpendHistory(100, 100);
    private final InMemoryCustomerBudgetStore customerBudgets = new InMemoryCustomerBudgetStore();
    private final InMemoryCustomerSpend customerSpend = new InMemoryCustomerSpend();

    private WebTestClient client(TierMode mode) {
        return client(mode, new HeuristicTierClassifier(200, 4));
    }

    private WebTestClient client(TierMode mode, TierClassifier classifier) {
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor(anyString())).thenReturn(Optional.empty());
        when(routingSource.routeFor("smart")).thenReturn(Optional.of(RouteConfig.tiered(
                "smart", new TierPolicy("smart-cheap", "smart-strong", mode, classifier))));
        when(routingSource.routeFor("smart-cheap")).thenReturn(Optional.of(
                new RouteConfig("smart-cheap", List.of(new ChainMember("small", "small-model", null)))));
        when(routingSource.routeFor("smart-strong")).thenReturn(Optional.of(
                new RouteConfig("smart-strong", List.of(new ChainMember("frontier", "frontier-model", null)))));
        when(routingSource.routeFor("tiny")).thenReturn(Optional.of(
                new RouteConfig("tiny", List.of(new ChainMember("small", "tiny-model", null)))));
        when(apiKeyLookupPort.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        when(routingSource.routeFor("plain")).thenReturn(Optional.of(
                new RouteConfig("plain", List.of(new ChainMember("small", "small-model", null)))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(costModelPort.pricingFor("small", "small-model")).thenReturn(Optional.of(pricing("small", "small-model", "1", "2")));
        when(costModelPort.pricingFor("small", "tiny-model")).thenReturn(Optional.of(pricing("small", "tiny-model", "1", "1")));
        when(costModelPort.pricingFor("frontier", "frontier-model")).thenReturn(Optional.of(pricing("frontier", "frontier-model", "10", "30")));
        when(chatCompletionUseCase.complete(any())).thenAnswer(invocation -> {
            ChatCompletionRequest request = invocation.getArgument(0);
            if (request.model().equals("tiny")) {
                return new ProviderResponse.Completion(new ChatCompletionResponse("c1", "chat.completion", 1L, "tiny",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "cheap"), "stop")), Usage.of(1, 1)),
                        "small", 1, List.of("small"));
            }
            String provider = request.model().equals("smart-cheap") ? "small" : "frontier";
            return new ProviderResponse.Completion(response(request.model()), provider, 1, List.of(provider));
        });
        var controller = new ChatCompletionController(
                chatCompletionUseCase,
                chatStreamUseCase,
                apiKeyLookupPort,
                quotaPort,
                ipRateLimitPort,
                mock(TokenEstimator.class),
                cachePort,
                routingSource,
                metricsPort,
                requestLogPort,
                costModelPort,
                mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,
                new ChatCompletionDtoMapper(),
                Schedulers.immediate(),
                true,
                0.94,
                TestSessionGates.unguarded());
        controller.setTierSavingsLedger(ledger);
        controller.setSpendAnomalyMonitor(new com.aether.gateway.core.domain.anomaly.SpendAnomalyMonitor(
                new com.aether.gateway.quota.inmemory.InMemorySpendAnomalyStore(), com.aether.gateway.core.port.SpendAnomalyNotifierPort.NONE,
                java.time.Clock.systemUTC(), Duration.ofMinutes(5), Duration.ofHours(24), spendHistory));
        controller.setCustomerBudgetStore(customerBudgets);
        controller.setCustomerSpend(customerSpend);
        return WebTestClient.bindToController(controller).build();
    }

    private static ModelPricing pricing(String provider, String model, String inputPerMillion, String outputPerMillion) {
        return new ModelPricing(provider, model, new BigDecimal(inputPerMillion), new BigDecimal(outputPerMillion),
                BigDecimal.ZERO, BigDecimal.ZERO, null);
    }

    private static ChatCompletionResponse response(String model) {
        return new ChatCompletionResponse("r1", "chat.completion", 1L, model,
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Paris"), "stop")), Usage.of(5, 1));
    }

    private static ChatCompletionRequestDto ask(String model, String content) {
        return new ChatCompletionRequestDto(model, List.of(new ChatMessageDto("user", content)), false, null, null, null);
    }

    private WebTestClient.ResponseSpec post(WebTestClient client, ChatCompletionRequestDto body, String tierHeader) {
        var request = client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON);
        if (tierHeader != null) {
            request = request.header("X-Aether-Tier", tierHeader);
        }
        return request.bodyValue(body).exchange();
    }

    private String routedModel() {
        var routed = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase, org.mockito.Mockito.atLeastOnce()).complete(routed.capture());
        return routed.getAllValues().getLast().model();
    }

    private RequestLogEntry loggedEntry() {
        var logged = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort).log(logged.capture());
        return logged.getValue();
    }

    @Test
    void anEasyPromptOnAnActiveTieredRouteIsServedByTheCheapTier() {
        post(client(TierMode.ACTIVE), ask("smart", "What is the capital of France?"), null)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Tier", "cheap")
                .expectHeader().valueEquals("X-Aether-Tier-Classified", "cheap")
                .expectHeader().valueEquals("X-Aether-Provider", "small");

        assertThat(routedModel()).isEqualTo("smart-cheap");
    }

    @Test
    void aHardPromptOnAnActiveTieredRouteIsServedByTheStrongTier() {
        post(client(TierMode.ACTIVE), ask("smart", "a".repeat(500)), null)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Tier", "strong");

        assertThat(routedModel()).isEqualTo("smart-strong");
    }

    @Test
    void shadowModeKeepsTheStrongTierButReportsWhatTheClassifierWouldHaveChosen() {
        post(client(TierMode.SHADOW), ask("smart", "What is the capital of France?"), null)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Tier", "strong")
                .expectHeader().valueEquals("X-Aether-Tier-Classified", "cheap");

        assertThat(routedModel()).isEqualTo("smart-strong");
        verify(metricsPort).recordTierDecision("smart",
                new TierDecision(Tier.CHEAP, Tier.STRONG, "smart-strong", TierDecision.Source.SHADOW));
    }

    @Test
    void aClientCanForceATier() {
        post(client(TierMode.ACTIVE), ask("smart", "What is the capital of France?"), "strong")
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Tier", "strong");

        assertThat(routedModel()).isEqualTo("smart-strong");
    }

    @Test
    void anUnknownForcedTierIsABadRequest() {
        post(client(TierMode.ACTIVE), ask("smart", "hi"), "medium")
                .expectStatus().isBadRequest();

        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void theRequestLogKeepsTheTieredAliasAndBothTiers() {
        post(client(TierMode.SHADOW), ask("smart", "What is the capital of France?"), null).expectStatus().isOk();

        RequestLogEntry entry = loggedEntry();
        assertThat(entry.routeAlias()).isEqualTo("smart");
        assertThat(entry.provider()).isEqualTo("frontier");
        assertThat(entry.model()).isEqualTo("frontier-model");
        assertThat(entry.tier()).isEqualTo("strong");
        assertThat(entry.tierClassified()).isEqualTo("cheap");
    }

    @Test
    void anUntieredRouteHasNoTierHeaderAndIgnoresTheOverride() {
        post(client(TierMode.ACTIVE), ask("plain", "hi"), "strong")
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Tier");

        assertThat(routedModel()).isEqualTo("plain");
        assertThat(loggedEntry().tier()).isNull();
        verify(metricsPort, never()).recordTierDecision(any(), any());
    }

    @Test
    void aCheapTierResponseReportsWhatItSavedAgainstTheStrongTier() {
        post(client(TierMode.ACTIVE), ask("smart", "What is the capital of France?"), null)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cost-USD", "0.000007")
                .expectHeader().valueEquals("X-Aether-Tier-Savings-USD", "0.000073");

        verify(metricsPort).recordTierSavings("smart", 0.000073);
    }

    @Test
    void aStrongTierResponseSavesNothing() {
        post(client(TierMode.SHADOW), ask("smart", "What is the capital of France?"), null)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Tier-Savings-USD", "0");
    }

    @Test
    void theSavingsLedgerTotalsTieredRequestsPerRoute() {
        var client = client(TierMode.ACTIVE);
        post(client, ask("smart", "What is the capital of France?"), null).expectStatus().isOk();
        post(client, ask("smart", "a".repeat(500)), null).expectStatus().isOk();

        assertThat(ledger.snapshot()).singleElement().satisfies(route -> {
            assertThat(route.route()).isEqualTo("smart");
            assertThat(route.requests()).isEqualTo(2);
            assertThat(route.cheapRequests()).isEqualTo(1);
            assertThat(route.costUsd()).isEqualByComparingTo("0.000087");
            assertThat(route.estimatedSavingsUsd()).isEqualByComparingTo("0.000073");
        });
    }

    @Test
    void anUntieredRouteReportsNoTierSavings() {
        post(client(TierMode.ACTIVE), ask("plain", "hi"), null)
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Tier-Savings-USD");

        assertThat(ledger.snapshot()).isEmpty();
    }

    @Test
    void aModelClassifierAsksItsRouteThroughTheGateway() {
        post(client(TierMode.ACTIVE, ModelTierClassifier.unbound("tiny", Duration.ofSeconds(2))), ask("smart", "a".repeat(500)), null)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Tier", "cheap");

        assertThat(routedModel()).isEqualTo("smart-cheap");
    }

    @Test
    void aRequestRewrittenToATierKeepsItsCustomerAndFeatureAttribution() {
        client(TierMode.ACTIVE).post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("X-Aether-Customer-Id", "acme")
                .header("X-Aether-Feature-Id", "search")
                .bodyValue(ask("smart", "What is the capital of France?"))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Tier", "cheap");

        RequestLogEntry entry = loggedEntry();
        assertThat(entry.customerId()).isEqualTo("acme");
        assertThat(entry.featureId()).isEqualTo("search");
    }

    @Test
    void theRequestLogRecordsWhatACheapTierRequestSaved() {
        post(client(TierMode.ACTIVE), ask("smart", "What is the capital of France?"), null).expectStatus().isOk();

        assertThat(loggedEntry().tierSavingsUsd()).isEqualByComparingTo("0.000073");
    }

    @Test
    void anUntieredRequestLogsNoTierSavings() {
        post(client(TierMode.ACTIVE), ask("plain", "hi"), null).expectStatus().isOk();

        assertThat(loggedEntry().tierSavingsUsd()).isNull();
    }

    @Test
    void aStreamedCheapTierResponseEndsWithWhatItSaved() {
        WebTestClient client = client(TierMode.ACTIVE);
        when(chatStreamUseCase.stream(any())).thenReturn(JdkFlowAdapter.publisherToFlowPublisher(Flux.just(
                new ProviderResponse.StreamChunk("s", 0, "Paris", false, List.of(), null),
                new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop", Usage.of(5, 1)))));

        String body = String.join("\n", post(client, new ChatCompletionRequestDto("smart",
                        List.of(new ChatMessageDto("user", "What is the capital of France?")), true, null, null, null), null)
                .expectStatus().isOk()
                .returnResult(String.class).getResponseBody().collectList().block(Duration.ofSeconds(5)));

        assertThat(body).contains("\"tier_savings_usd\":0.000073");
    }

    @Test
    void aStreamedUntieredResponseCarriesNoTierSavings() {
        WebTestClient client = client(TierMode.ACTIVE);
        when(chatStreamUseCase.stream(any())).thenReturn(JdkFlowAdapter.publisherToFlowPublisher(Flux.just(
                new ProviderResponse.StreamChunk("s", 0, "", true, List.of(), "stop", Usage.of(5, 1)))));

        String body = String.join("\n", post(client, new ChatCompletionRequestDto("plain",
                        List.of(new ChatMessageDto("user", "hi")), true, null, null, null), null)
                .expectStatus().isOk()
                .returnResult(String.class).getResponseBody().collectList().block(Duration.ofSeconds(5)));

        assertThat(body).contains("\"aether\"").doesNotContain("tier_savings_usd");
    }

    @Test
    void theModelClassifiersOwnCallIsLoggedAndChargedToTheCallersKey() {
        client(TierMode.ACTIVE, ModelTierClassifier.unbound("tiny", Duration.ofSeconds(2)))
                .post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY)
                .bodyValue(ask("smart", "What is the capital of France?"))
                .exchange()
                .expectStatus().isOk();

        var logged = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort, times(2)).log(logged.capture());
        RequestLogEntry classifierCall = logged.getAllValues().stream()
                .filter(entry -> entry.routeAlias().equals("tiny")).findFirst().orElseThrow();
        assertThat(classifierCall.apiKeyId()).hasToString(KEY_ID);
        assertThat(classifierCall.provider()).isEqualTo("small");
        assertThat(classifierCall.model()).isEqualTo("tiny-model");
        assertThat(classifierCall.costUsd()).isEqualByComparingTo("0.000002");
        assertThat(classifierCall.status()).isEqualTo("OK");
        verify(quotaPort, times(2)).checkAndReserve(any(), anyString(), anyLong());
        verify(quotaPort).reconcile(eq(KEY_ID), anyString(), eq(2L));
        verify(quotaPort, times(2)).releaseConcurrencySlot(eq(KEY_ID), anyString());
    }

    @Test
    void theModelClassifiersOwnCallCountsTowardsTheKeysSpendAnomalyWindow() {
        client(TierMode.ACTIVE, ModelTierClassifier.unbound("tiny", Duration.ofSeconds(2)))
                .post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY)
                .bodyValue(ask("smart", "What is the capital of France?"))
                .exchange()
                .expectStatus().isOk();

        var logged = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort, times(2)).log(logged.capture());
        BigDecimal charged = logged.getAllValues().stream().map(RequestLogEntry::costUsd).reduce(BigDecimal.ZERO, BigDecimal::add);
        assertThat(spendHistory.sum(KEY_ID, Long.MIN_VALUE / 2, Long.MAX_VALUE / 2)).isEqualByComparingTo(charged);
        assertThat(charged).isGreaterThan(new BigDecimal("0.000002"));
    }

    @Test
    void aClassifierCallTheKeysQuotaRejectsIsNotMadeAndTheStrongTierServes() {
        WebTestClient client = client(TierMode.ACTIVE, ModelTierClassifier.unbound("tiny", Duration.ofSeconds(2)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenReturn(new QuotaDecision.Rejected("budget_exceeded", 0));

        client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY)
                .bodyValue(ask("smart", "What is the capital of France?"))
                .exchange()
                .expectHeader().valueEquals("X-Aether-Tier", "strong");

        verify(chatCompletionUseCase, never()).complete(org.mockito.ArgumentMatchers.argThat(r -> r.model().equals("tiny")));
    }

    @Test
    void theClassifiersOwnCallCountsAgainstTheCallersCustomerBudget() {
        customerBudgets.save(KEY_ID, new CustomerBudgets(new BigDecimal("100"), java.util.Map.of()));

        client(TierMode.ACTIVE, ModelTierClassifier.unbound("tiny", Duration.ofSeconds(2)))
                .post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY)
                .header("X-Aether-Customer-Id", "acme")
                .bodyValue(ask("smart", "What is the capital of France?"))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Tier", "cheap");

        assertThat(customerSpend.spentThisMonth(KEY_ID, "acme")).isEqualByComparingTo("0.000009");
    }

    @Test
    void aClassifierCallOverTheCustomersBudgetIsNotMadeAndTheStrongTierServes() {
        WebTestClient client = client(TierMode.ACTIVE, ModelTierClassifier.unbound("tiny", Duration.ofSeconds(2)));
        customerBudgets.save(KEY_ID, new CustomerBudgets(new BigDecimal("100"), java.util.Map.of()));
        customerSpend.charge(KEY_ID, "acme", new BigDecimal("100"));

        client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY)
                .header("X-Aether-Customer-Id", "acme")
                .bodyValue(ask("smart", "What is the capital of France?"))
                .exchange()
                .expectHeader().valueEquals("X-Aether-Tier", "strong");

        verify(chatCompletionUseCase, never()).complete(org.mockito.ArgumentMatchers.argThat(r -> r.model().equals("tiny")));
    }
}
