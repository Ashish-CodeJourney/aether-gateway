package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.cache.SemanticCacheJudge;
import com.aether.gateway.core.domain.receipt.ReceiptKeyRing;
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
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerCacheVerifyTest {

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000001";
    private static final String CACHED_BODY = """
            {"id":"cached","object":"chat.completion","created":1,"model":"chat",
             "choices":[{"index":0,"message":{"role":"assistant","content":"Paris"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":5,"completion_tokens":1,"total_tokens":6}}""";

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ChatStreamUseCase chatStreamUseCase = mock(ChatStreamUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final ReceiptKeyRing ring = ReceiptKeyRing.generate("k1");

    private WebTestClient client(CacheDecision decision, Function<ChatCompletionRequest, String> judge) {
        return client(decision, judge, Duration.ofSeconds(2));
    }

    private WebTestClient client(CacheDecision decision, Function<ChatCompletionRequest, String> judge, Duration timeout) {
        return client(decision, judge, timeout, false);
    }

    private WebTestClient client(CacheDecision decision, Function<ChatCompletionRequest, String> judge, Duration timeout, boolean template) {
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor(anyString())).thenReturn(Optional.empty());
        when(routingSource.routeFor("chat")).thenReturn(Optional.of(new RouteConfig("chat",
                List.of(new ChainMember("frontier", "frontier-model", null)),
                new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofHours(1), true, template,
                        Optional.of(new RouteCacheConfig.Verify("judge", timeout))))));
        when(routingSource.routeFor("judge")).thenReturn(Optional.of(
                new RouteConfig("judge", List.of(new ChainMember("small", "judge-model", null)))));
        when(apiKeyLookupPort.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(decision);
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(costModelPort.pricingFor("small", "judge-model")).thenReturn(Optional.of(pricing("small", "judge-model", "1000", "1000")));
        when(costModelPort.pricingFor("frontier", "frontier-model")).thenReturn(Optional.of(pricing("frontier", "frontier-model", "10000", "30000")));
        when(chatCompletionUseCase.complete(any())).thenAnswer(invocation -> {
            ChatCompletionRequest request = invocation.getArgument(0);
            if (request.model().equals("judge")) {
                return new ProviderResponse.Completion(new ChatCompletionResponse("j1", "chat.completion", 1L, "judge",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", judge.apply(request)), "stop")), Usage.of(10, 1)),
                        "small", 1, List.of("small"));
            }
            return new ProviderResponse.Completion(new ChatCompletionResponse("r1", "chat.completion", 1L, "chat",
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Vienna"), "stop")), Usage.of(5, 1)),
                    "frontier", 1, List.of("frontier"));
        });
        var controller = new ChatCompletionController(
                chatCompletionUseCase, chatStreamUseCase, apiKeyLookupPort, quotaPort, ipRateLimitPort,
                mock(TokenEstimator.class), cachePort, routingSource, metricsPort, requestLogPort, costModelPort,
                mock(PromptRegistryPort.class), keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,
                new ChatCompletionDtoMapper(), Schedulers.immediate(), true, 0.94, TestSessionGates.unguarded());
        controller.setReceipts(new ReceiptIssuer(ring, keyId -> true));
        return WebTestClient.bindToController(controller).build();
    }

    private static ModelPricing pricing(String provider, String model, String inputPerMillion, String outputPerMillion) {
        return new ModelPricing(provider, model, new BigDecimal(inputPerMillion), new BigDecimal(outputPerMillion),
                BigDecimal.ZERO, BigDecimal.ZERO, null);
    }

    private static CacheDecision.SemanticHit nearMatch() {
        return new CacheDecision.SemanticHit("e1", CACHED_BODY, 0.95);
    }

    private static WebTestClient.ResponseSpec ask(WebTestClient client) {
        return client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("Authorization", "Bearer " + RAW_KEY)
                .bodyValue(new ChatCompletionRequestDto("chat",
                        List.of(new ChatMessageDto("user", "What is the capital of Austria?")), false, null, null, null))
                .exchange();
    }

    private List<RequestLogEntry> logged(int count) {
        var logged = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort, times(count)).log(logged.capture());
        return logged.getAllValues();
    }

    private void verifyProviderCalled(int times) {
        verify(chatCompletionUseCase, times(times)).complete(argThat(r -> r != null && r.model().equals("chat")));
    }

    private static JsonNode receipt(WebTestClient.ResponseSpec response) {
        String header = response.returnResult(String.class).getResponseHeaders().getFirst("X-Aether-Receipt");
        assertThat(header).isNotNull();
        return JsonMapper.builder().build().readTree(new String(Base64.getUrlDecoder().decode(header), StandardCharsets.UTF_8));
    }

    @Test
    void aNearMatchTheJudgeRejectsIsNotServedAndTheProviderAnswers() {
        ask(client(nearMatch(), q -> "no"))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cache", "SEMANTIC_REJECTED")
                .expectHeader().valueEquals("X-Aether-Provider", "frontier")
                .expectBody().jsonPath("$.choices[0].message.content").isEqualTo("Vienna");

        verifyProviderCalled(1);
    }

    @Test
    void theProvidersAnswerToARejectedNearMatchIsCached() {
        ask(client(nearMatch(), q -> "no")).expectStatus().isOk();

        verify(cachePort).store(eq(KEY_ID), any(), anyString(), eq(Duration.ofHours(1)), any());
    }

    @Test
    void aNearMatchTheJudgeConfirmsIsServedFromTheCache() {
        ask(client(nearMatch(), q -> "yes"))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cache", "SEMANTIC_VERIFIED_HIT")
                .expectHeader().valueEquals("X-Aether-Similarity", "0.95")
                .expectBody().jsonPath("$.choices[0].message.content").isEqualTo("Paris");

        verifyProviderCalled(0);
    }

    @Test
    void theJudgeIsAskedAboutTheNewQuestionAndTheCachedAnswer() {
        ask(client(nearMatch(), q -> "yes")).expectStatus().isOk();

        verify(chatCompletionUseCase).complete(argThat(r -> r != null && r.model().equals("judge")
                && r.messages().getLast().content().contains("What is the capital of Austria?")
                && r.messages().getLast().content().contains("Paris")));
    }

    @Test
    void aJudgeErrorFailsClosedToAMiss() {
        ask(client(nearMatch(), q -> {
            throw new IllegalStateException("judge down");
        }))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cache", "SEMANTIC_REJECTED")
                .expectBody().jsonPath("$.choices[0].message.content").isEqualTo("Vienna");

        verifyProviderCalled(1);
        verify(metricsPort).recordCacheVerification(eq("chat"), eq(SemanticCacheJudge.Verdict.ERROR), any());
    }

    @Test
    void aJudgesAnswerThatItsProviderBlockedIsStillChargedAtTheUsageReportedForIt() {
        WebTestClient client = client(nearMatch(), q -> "unused");
        doReturn(new ProviderResponse.ProviderError("content_filtered", "blocked", 400, false, 1, List.of("small"))
                .withUsage(Optional.of(Usage.of(10, 1))))
                .when(chatCompletionUseCase).complete(argThat(request -> request != null && request.model().equals("judge")));

        ask(client).expectStatus().isOk().expectHeader().valueEquals("X-Aether-Cache", "SEMANTIC_REJECTED");

        RequestLogEntry judgeCall = logged(2).stream().filter(entry -> entry.routeAlias().equals("judge")).findFirst().orElseThrow();
        assertThat(judgeCall.status()).isEqualTo("FAILED");
        assertThat(judgeCall.errorCode()).isEqualTo("content_filtered");
        assertThat(judgeCall.provider()).isEqualTo("small");
        assertThat(judgeCall.costUsd()).isEqualByComparingTo("0.011");
        verify(quotaPort).reconcile(eq(KEY_ID), anyString(), eq(11L));
    }

    @Test
    void aJudgeTimeoutFailsClosedToAMiss() {
        ask(client(nearMatch(), q -> {
            try {
                Thread.sleep(3_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "yes";
        }, Duration.ofMillis(100)))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cache", "SEMANTIC_REJECTED");

        verifyProviderCalled(1);
        verify(metricsPort).recordCacheVerification(eq("chat"), eq(SemanticCacheJudge.Verdict.TIMEOUT), any());
    }

    /** The request and the judge's call each reserve on the key; both must be settled, whatever the judge does. */
    @Test
    void aJudgeCallThatFailsKeepsNothingReserved() {
        ask(client(nearMatch(), q -> {
            throw new IllegalStateException("judge down");
        })).expectStatus().isOk();

        assertEveryReservationSettledOnce(2);
    }

    @Test
    void aJudgeCallThatIsGivenUpOnKeepsNothingReserved() {
        ask(client(nearMatch(), q -> {
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                throw new java.util.concurrent.CancellationException();
            }
            return "yes";
        }, Duration.ofMillis(100))).expectStatus().isOk();

        assertEveryReservationSettledOnce(2);
    }

    private void assertEveryReservationSettledOnce(int reservations) {
        var reserved = ArgumentCaptor.forClass(String.class);
        verify(quotaPort, times(reservations)).checkAndReserve(any(), reserved.capture(), anyLong());
        assertThat(reserved.getAllValues()).doesNotHaveDuplicates().allSatisfy(requestId -> {
            verify(quotaPort, org.mockito.Mockito.timeout(20_000).times(1)).reconcile(eq(KEY_ID), eq(requestId), anyLong());
            verify(quotaPort, org.mockito.Mockito.timeout(20_000).times(1)).releaseConcurrencySlot(KEY_ID, requestId);
        });
    }

    @Test
    void anExactHitIsServedWithoutAskingTheJudge() {
        ask(client(new CacheDecision.ExactHit("e1", CACHED_BODY), q -> "no"))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cache", "EXACT_HIT")
                .expectHeader().doesNotExist("X-Aether-Cache-Verify-Ms");

        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void theJudgesLatencyAndCostAreReportedOnTheResponse() {
        ask(client(nearMatch(), q -> "yes"))
                .expectStatus().isOk()
                .expectHeader().exists("X-Aether-Cache-Verify-Ms")
                .expectHeader().valueEquals("X-Aether-Cache-Verify-Cost-USD", "0.011");
    }

    @Test
    void theJudgesCallIsLoggedChargedToTheCallersKeyAndLinkedToTheRequestItJudged() {
        ask(client(nearMatch(), q -> "no")).expectStatus().isOk();

        List<RequestLogEntry> entries = logged(2);
        RequestLogEntry judgeCall = entries.stream().filter(e -> e.routeAlias().equals("judge")).findFirst().orElseThrow();
        RequestLogEntry judged = entries.stream().filter(e -> e.routeAlias().equals("chat")).findFirst().orElseThrow();
        assertThat(judgeCall.apiKeyId()).hasToString(KEY_ID);
        assertThat(judgeCall.provider()).isEqualTo("small");
        assertThat(judgeCall.model()).isEqualTo("judge-model");
        assertThat(judgeCall.costUsd()).isEqualByComparingTo("0.011");
        assertThat(judgeCall.linkedRequestId()).isEqualTo(judged.id());
        assertThat(judged.cacheOutcome()).isEqualTo("SEMANTIC_REJECTED");
        assertThat(judged.linkedRequestId()).isNull();
        verify(quotaPort, times(2)).checkAndReserve(any(), anyString(), anyLong());
        verify(quotaPort).reconcile(eq(KEY_ID), anyString(), eq(11L));
    }

    @Test
    void aJudgeCallTheKeysQuotaRefusesIsNotMadeAndTheNearMatchIsNotServed() {
        WebTestClient client = client(nearMatch(), q -> "yes");
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false))
                .thenReturn(new QuotaDecision.Rejected("budget_exceeded", 0));

        ask(client).expectStatus().isOk().expectHeader().valueEquals("X-Aether-Cache", "SEMANTIC_REJECTED");

        verify(chatCompletionUseCase, never()).complete(argThat(r -> r != null && r.model().equals("judge")));
        verifyProviderCalled(1);
    }

    @Test
    void aVerifiedHitsReceiptCountsTheJudgesCostAgainstWhatTheCacheSaved() {
        JsonNode receipt = receipt(ask(client(nearMatch(), q -> "yes")).expectStatus().isOk());

        assertThat(receipt.get("cache").asString()).isEqualTo("semantic");
        assertThat(new BigDecimal(receipt.get("cost_usd").asString())).isEqualByComparingTo("0.011");
        assertThat(new BigDecimal(receipt.get("cost_without_gateway_usd").asString())).isEqualByComparingTo("0.08");
        assertThat(new BigDecimal(receipt.get("cost_saved_usd").asString())).isEqualByComparingTo("0.069");
    }

    @Test
    void aRejectedNearMatchsReceiptCountsTheJudgeAsCostWithNothingSavedByTheCache() {
        JsonNode receipt = receipt(ask(client(nearMatch(), q -> "no")).expectStatus().isOk());

        assertThat(receipt.get("cache").asString()).isEqualTo("miss");
        assertThat(new BigDecimal(receipt.get("cost_usd").asString())).isEqualByComparingTo("0.091");
        assertThat(new BigDecimal(receipt.get("cost_without_gateway_usd").asString())).isEqualByComparingTo("0.08");
        assertThat(new BigDecimal(receipt.get("cost_saved_usd").asString())).isEqualByComparingTo("-0.011");
        assertThat(receipt.get("tokens_saved").asLong()).isZero();
    }

    @Test
    void everyVerdictIsRecordedForTheRoute() {
        ask(client(nearMatch(), q -> "yes")).expectStatus().isOk();

        verify(metricsPort).recordCacheVerification(eq("chat"), eq(SemanticCacheJudge.Verdict.CONFIRMED), any());
    }

    @Test
    void aTemplatedNearMatchIsJudgedAndTheRejectedRequestIsStoredUnderItsTemplate() {
        ask(client(nearMatch(), q -> "no", Duration.ofSeconds(2), true))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cache", "SEMANTIC_REJECTED");

        verify(cachePort).lookup(anyString(), argThat(r -> r != null && r.cacheTemplate() != null), any(), anyBoolean());
        verify(cachePort).store(eq(KEY_ID), argThat(r -> r != null && r.cacheTemplate() != null), anyString(), any(), any());
        verify(chatCompletionUseCase).complete(argThat(r -> r != null && r.model().equals("judge")));
    }

    @Test
    void aTemplatedNearMatchTheJudgeConfirmsIsServed() {
        ask(client(nearMatch(), q -> "yes", Duration.ofSeconds(2), true))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cache", "SEMANTIC_VERIFIED_HIT");

        verifyProviderCalled(0);
    }
}
