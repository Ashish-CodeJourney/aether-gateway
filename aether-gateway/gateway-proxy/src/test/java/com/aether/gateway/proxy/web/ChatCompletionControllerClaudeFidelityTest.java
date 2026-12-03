package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.PromptVersion;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RequestMetrics;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.ThinkingConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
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
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerClaudeFidelityTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String KEY_ID = "3f0e6c1e-8a43-4c55-9d0e-0b6f1a2b3c4d";

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ChatStreamUseCase chatStreamUseCase = mock(ChatStreamUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final TokenEstimator tokenEstimator = mock(TokenEstimator.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final PromptRegistryPort promptRegistryPort = mock(PromptRegistryPort.class);

    private WebTestClient client(Integer maxReasoningBudget) {
        var key = new ApiKeyContext(KEY_ID, 10, 5, 10_000_000L, maxReasoningBudget);
        when(apiKeyLookupPort.findByRawKey("aeth_real")).thenReturn(Optional.of(key));
        when(tokenEstimator.estimatePessimisticTotal(any())).thenReturn(50L);
        when(quotaPort.checkAndReserve(eq(key), anyString(), anyLong())).thenReturn(new QuotaDecision.Allowed("req-1", 9_000_000, false));
        when(routingSource.routeFor("claude")).thenReturn(Optional.of(new RouteConfig(
                "claude", List.of(new ChainMember("anthropic-main", "claude-sonnet-4-5", 100)),
                new RouteCacheConfig(false, OptionalDouble.empty(), Duration.ofMinutes(5), false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Bypass("off"));
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(costModelPort.pricingFor("anthropic-main", "claude-sonnet-4-5")).thenReturn(Optional.of(new ModelPricing(
                "anthropic-main", "claude-sonnet-4-5", new BigDecimal("3.00"), new BigDecimal("15.00"),
                new BigDecimal("3.75"), new BigDecimal("0.30"))));
        var controller = new ChatCompletionController(
                chatCompletionUseCase, chatStreamUseCase, apiKeyLookupPort, quotaPort, mock(IpRateLimitPort.class), tokenEstimator,
                cachePort, routingSource, metricsPort, requestLogPort, costModelPort, promptRegistryPort,
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,  new ChatCompletionDtoMapper(), Schedulers.immediate(), false, 0.94, TestSessionGates.unguarded());
        return WebTestClient.bindToController(controller).build();
    }

    private static ProviderResponse.Completion completion(Usage usage) {
        var response = new ChatCompletionResponse("msg_1", "chat.completion", 1L, "claude-sonnet-4-5",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")), usage);
        return new ProviderResponse.Completion(response, "anthropic-main", 1, List.of("anthropic-main"));
    }

    private static ChatCompletionRequestDto request(boolean stream, String thinkingJson) {
        return new ChatCompletionRequestDto("claude", List.of(new ChatMessageDto("user", "hi")), stream, null, null, null, null,
                thinkingJson == null ? null : JSON.readTree(thinkingJson), null);
    }

    private static ChatCompletionRequestDto effortRequest(String effort) {
        return new ChatCompletionRequestDto("claude", List.of(new ChatMessageDto("user", "hi")), false, null, null, null, null, null, effort);
    }

    private WebTestClient.ResponseSpec post(WebTestClient client, ChatCompletionRequestDto body) {
        return client.post()
                .uri("/v1/chat/completions")
                .header("Authorization", "Bearer aeth_real")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange();
    }

    private RequestMetrics recordedMetrics() {
        var metrics = ArgumentCaptor.forClass(RequestMetrics.class);
        verify(metricsPort, timeout(1000)).recordRequest(metrics.capture());
        return metrics.getValue();
    }

    @Test
    void exposesProviderCacheTokenHeadersAndPricesEachInputKindSeparately() {
        when(chatCompletionUseCase.complete(any())).thenReturn(completion(Usage.withCache(1_000_000, 0, 2_000_000, 1_000_000)));

        post(client(null), request(false, null))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Provider-Cache-Read-Tokens", "1000000")
                .expectHeader().valueEquals("X-Aether-Provider-Cache-Write-Tokens", "2000000")
                .expectHeader().valueEquals("X-Aether-Cost-USD", "10.80");
    }

    @Test
    void recordsProviderCacheSavingsAndCacheTokensInMetrics() {
        when(chatCompletionUseCase.complete(any())).thenReturn(completion(Usage.withCache(0, 0, 0, 1_000_000)));

        post(client(null), request(false, null)).expectStatus().isOk();

        RequestMetrics metrics = recordedMetrics();
        assertThat(metrics.providerCacheSavedUsd()).isEqualTo(2.70);
        assertThat(metrics.cacheReadTokens()).isEqualTo(1_000_000);
        assertThat(metrics.cacheWriteTokens()).isZero();
    }

    @Test
    void reconcilesQuotaAgainstEveryInputTokenKindPlusOutputIncludingThinking() {
        when(chatCompletionUseCase.complete(any())).thenReturn(completion(Usage.withCache(10, 500, 200, 3000)));

        post(client(null), request(false, null)).expectStatus().isOk();

        verify(quotaPort).reconcile(KEY_ID, "req-1", 3710);
    }

    @Test
    void pricesAStreamsReportedCacheUsage() {
        when(chatStreamUseCase.stream(any())).thenReturn(JdkFlowAdapter.publisherToFlowPublisher(Flux.just(
                new ProviderResponse.StreamChunk("s", 0, "hi", false),
                new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop", Usage.withCache(0, 0, 0, 1_000_000)))));

        post(client(null), request(true, null)).expectStatus().isOk().returnResult(String.class).getResponseBody()
                .collectList().block(Duration.ofSeconds(5));

        var entry = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort, timeout(1000)).log(entry.capture());
        assertThat(entry.getValue().costUsd()).isEqualByComparingTo("0.30");
        assertThat(recordedMetrics().providerCacheSavedUsd()).isEqualTo(2.70);
    }

    @Test
    void rejectsAThinkingBudgetAboveTheKeysMaximumWithA400BeforeReservingQuota() {
        post(client(4096), request(false, "{\"type\":\"enabled\",\"budget_tokens\":4097}"))
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.detail").value(detail -> assertThat(detail.toString()).contains("4097").contains("4096"));

        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void rejectsAReasoningEffortWhoseBudgetExceedsTheKeysMaximumWhicheverProviderServesIt() {
        post(client(8192), effortRequest("high"))
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.detail").value(detail -> assertThat(detail.toString()).contains("16384").contains("8192"));

        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void allowsAReasoningEffortWhoseBudgetFitsTheKeysMaximum() {
        when(chatCompletionUseCase.complete(any())).thenReturn(completion(Usage.of(1, 1)));

        post(client(8192), effortRequest("medium")).expectStatus().isOk();
    }

    @Test
    void aZeroMaximumRefusesAnyReasoning() {
        post(client(0), effortRequest("low")).expectStatus().isBadRequest();
    }

    @Test
    void allowsAThinkingBudgetEqualToTheKeysMaximum() {
        when(chatCompletionUseCase.complete(any())).thenReturn(completion(Usage.of(1, 1)));

        post(client(4096), request(false, "{\"type\":\"enabled\",\"budget_tokens\":4096}")).expectStatus().isOk();
    }

    @Test
    void keepsTheThinkingParamsWhenAPromptTemplateReplacesTheMessages() {
        when(promptRegistryPort.findByNameAndAlias("support", "prod")).thenReturn(Optional.of(new PromptVersion(
                "p1", "support", 1, List.of(new ChatMessage("user", "hello")), Set.of(), null, Instant.now())));
        when(chatCompletionUseCase.complete(any())).thenReturn(completion(Usage.of(1, 1)));
        var body = new ChatCompletionRequestDto("claude", null, false, null, null, Map.of(), null, null, "low");

        client(null).post()
                .uri("/v1/chat/completions")
                .header("Authorization", "Bearer aeth_real")
                .header("X-Aether-Prompt", "support@prod")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange()
                .expectStatus().isOk();

        var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase).complete(captor.capture());
        assertThat(captor.getValue().thinking()).isEqualTo(new ThinkingConfig(2048));
    }

    @Test
    void allowsAnyThinkingBudgetWhenTheKeyHasNoMaximum() {
        when(chatCompletionUseCase.complete(any())).thenReturn(completion(Usage.of(1, 1)));

        post(client(null), request(false, "{\"type\":\"enabled\",\"budget_tokens\":64000}")).expectStatus().isOk();
    }
}
