package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.PromptVersion;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.RequestMetrics;
import java.math.BigDecimal;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolsNotSupportedException;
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
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerCostTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ChatStreamUseCase chatStreamUseCase = mock(ChatStreamUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final PromptRegistryPort promptRegistryPort = mock(PromptRegistryPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);

    private WebTestClient clientWithClaudeRoute(CacheDecision cacheDecision) {
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor("claude")).thenReturn(Optional.of(new RouteConfig(
                "claude", List.of(new ChainMember("anthropic-main", "claude-haiku-5-5", 100)),
                new RouteCacheConfig(true, java.util.OptionalDouble.empty(), Duration.ofMinutes(5), false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(cacheDecision);
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(costModelPort.pricingFor("anthropic-main", "claude-haiku-5-5")).thenReturn(Optional.of(new ModelPricing(
                "anthropic-main", "claude-haiku-5-5", new BigDecimal("0.10"), new BigDecimal("0.50"))));
        var controller = new ChatCompletionController(
                chatCompletionUseCase,
                chatStreamUseCase,
                mock(ApiKeyLookupPort.class),
                mock(QuotaPort.class),
                ipRateLimitPort,
                mock(TokenEstimator.class),
                cachePort,
                routingSource,
                metricsPort,
                mock(RequestLogPort.class),
                costModelPort,
                promptRegistryPort,
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,
                new ChatCompletionDtoMapper(),
                Schedulers.immediate(),
                true,
                0.94,
                TestSessionGates.unguarded());
        return WebTestClient.bindToController(controller).build();
    }

    private static ChatCompletionResponse claudeResponse() {
        return new ChatCompletionResponse("msg_1", "chat.completion", 1L, "claude-haiku-5-5",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")),
                Usage.of(1_000_000, 1_000_000));
    }

    private static ChatCompletionRequestDto claudeRequest() {
        return new ChatCompletionRequestDto("claude", List.of(new ChatMessageDto("user", "hi")), false, null, null, null);
    }

    @Test
    void pricesARouteAliasByTheUpstreamModelTheServingProviderRan() {
        when(chatCompletionUseCase.complete(any())).thenReturn(
                new ProviderResponse.Completion(claudeResponse(), "anthropic-main", 1, List.of("anthropic-main")));

        clientWithClaudeRoute(new CacheDecision.Miss()).post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(claudeRequest())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cost-USD", "0.60");

        var metrics = ArgumentCaptor.forClass(RequestMetrics.class);
        verify(metricsPort).recordRequest(metrics.capture());
        assertThat(metrics.getValue().model()).isEqualTo("claude-haiku-5-5");
        assertThat(metrics.getValue().routeAlias()).isEqualTo("claude");
    }

    @Test
    void valuesACacheHitOnARouteAliasAtTheRoutesPrimaryUpstreamModelPrice() {
        String cachedBody = new ChatCompletionDtoMapper().toJson(new ChatCompletionDtoMapper().toDto(claudeResponse()));

        clientWithClaudeRoute(new CacheDecision.ExactHit("entry-1", cachedBody)).post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(claudeRequest())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cost-USD", "0");

        var metrics = ArgumentCaptor.forClass(RequestMetrics.class);
        verify(metricsPort).recordRequest(metrics.capture());
        assertThat(metrics.getValue().savedUsd()).isEqualTo(0.60);
    }

    @Test
    void namesTheUpstreamModelOnEveryStreamedChunkAsOpenAiClientsExpect() {
        var chunks = reactor.core.publisher.Flux.just(
                new ProviderResponse.StreamChunk("s", 0, "hi", false, List.of(), null),
                new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop"));
        when(chatStreamUseCase.stream(any())).thenReturn(reactor.adapter.JdkFlowAdapter.publisherToFlowPublisher(chunks));

        String body = clientWithClaudeRoute(new CacheDecision.Miss()).post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ChatCompletionRequestDto("claude", List.of(new ChatMessageDto("user", "hi")), true, null, null, null))
                .exchange()
                .expectStatus().isOk()
                .returnResult(String.class)
                .getResponseBody()
                .collectList()
                .map(lines -> String.join("\n", lines))
                .block(Duration.ofSeconds(5));

        assertThat(body).doesNotContain("\"model\":null");
        assertThat(body.split("\"model\":\"claude-haiku-5-5\"", -1)).hasSize(4);
    }

    @Test
    void flagsAndCountsARequestServedByAModelWithNoPrice() {
        when(chatCompletionUseCase.complete(any())).thenReturn(
                new ProviderResponse.Completion(claudeResponse(), "unpriced-main", 1, List.of("unpriced-main")));

        clientWithClaudeRoute(new CacheDecision.Miss()).post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(claudeRequest())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Cost-USD", "0")
                .expectHeader().valueEquals("X-Aether-Cost-Unpriced", "true");

        verify(metricsPort).unpricedRequest("unpriced-main", "claude");
    }

    @Test
    void aPricedRequestCarriesNoUnpricedFlag() {
        when(chatCompletionUseCase.complete(any())).thenReturn(
                new ProviderResponse.Completion(claudeResponse(), "anthropic-main", 1, List.of("anthropic-main")));

        clientWithClaudeRoute(new CacheDecision.Miss()).post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(claudeRequest())
                .exchange()
                .expectHeader().doesNotExist("X-Aether-Cost-Unpriced");

        verify(metricsPort, org.mockito.Mockito.never()).unpricedRequest(anyString(), anyString());
    }

    @Test
    void listsEveryProviderTriedWhenARequestFailedOver() {
        when(chatCompletionUseCase.complete(any())).thenReturn(
                new ProviderResponse.Completion(claudeResponse(), "anthropic-main", 1, List.of("mock-primary", "anthropic-main")));

        clientWithClaudeRoute(new CacheDecision.Miss()).post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(claudeRequest())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Provider", "anthropic-main")
                .expectHeader().valueEquals("X-Aether-Failover-Chain", "mock-primary,anthropic-main");
    }

    @Test
    void sendsNoFailoverChainHeaderWhenThereIsNoChainToReport() {
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(claudeResponse()));

        clientWithClaudeRoute(new CacheDecision.Miss()).post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(claudeRequest())
                .exchange()
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Failover-Chain");
    }
}
