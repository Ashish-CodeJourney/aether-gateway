package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RouteConfig;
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
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Issue #109: X-Aether-Customer-Id and X-Aether-Feature-Id attribute a request's cost on the request log. */
class ChatCompletionControllerAttributionTest {

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);

    private WebTestClient client() {
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor(anyString())).thenReturn(Optional.of(
                new RouteConfig("chat", List.of(new ChainMember("mock", "mock-model", null)))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(
                new ChatCompletionResponse("r1", "chat.completion", 1L, "chat",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Paris"), "stop")), Usage.of(5, 1)),
                "mock", 1, List.of("mock")));
        var controller = new ChatCompletionController(
                chatCompletionUseCase,
                mock(ChatStreamUseCase.class),
                mock(ApiKeyLookupPort.class),
                mock(QuotaPort.class),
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
        return WebTestClient.bindToController(controller).build();
    }

    private WebTestClient.ResponseSpec post(Map<String, String> headers) {
        var request = client().post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON);
        for (var header : headers.entrySet()) {
            request = request.header(header.getKey(), header.getValue());
        }
        return request.bodyValue(new ChatCompletionRequestDto("chat", List.of(new ChatMessageDto("user", "hi")), false, null, null, null))
                .exchange();
    }

    private RequestLogEntry loggedEntry() {
        var logged = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort).log(logged.capture());
        return logged.getValue();
    }

    @Test
    void theRequestLogRecordsTheCustomerAndFeatureTheCallerNamed() {
        post(Map.of("X-Aether-Customer-Id", "acme-corp", "X-Aether-Feature-Id", "doc-summary")).expectStatus().isOk();

        RequestLogEntry entry = loggedEntry();
        assertThat(entry.customerId()).isEqualTo("acme-corp");
        assertThat(entry.featureId()).isEqualTo("doc-summary");
    }

    @Test
    void aRequestWithoutAttributionHeadersIsLoggedUnattributed() {
        post(Map.of()).expectStatus().isOk();

        RequestLogEntry entry = loggedEntry();
        assertThat(entry.customerId()).isNull();
        assertThat(entry.featureId()).isNull();
    }

    @Test
    void aMalformedAttributionHeaderIsRefusedBeforeAnyProviderCall() {
        post(Map.of("X-Aether-Customer-Id", "not valid"))
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.title").isEqualTo("invalid_attribution");

        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void featureAttributedCostIsCountedPerFeature() {
        post(Map.of("X-Aether-Feature-Id", "doc-summary")).expectStatus().isOk();

        verify(metricsPort).recordFeatureRequest("doc-summary", 0.0);
    }
}
