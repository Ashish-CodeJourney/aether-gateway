package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.IpAllowlist;
import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PayloadLimitsPort;
import com.aether.gateway.quota.inmemory.InMemoryIpAllowlistStore;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerIpAllowlistTest {

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000035";

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);

    private WebTestClient client(List<String> allowlist, String peer, String... trustedProxies) {
        when(apiKeyLookupPort.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        when(routingSource.routeFor("claude")).thenReturn(Optional.of(new RouteConfig(
                "claude", List.of(new ChainMember("anthropic-main", "claude-haiku-5-5", 100)),
                new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofMinutes(5), false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(
                new ChatCompletionResponse("msg_1", "chat.completion", 1L, "claude-haiku-5-5",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "done"), "stop")), Usage.of(3, 2)),
                "anthropic-main", 1, List.of("anthropic-main")));
        var controller = new ChatCompletionController(
                chatCompletionUseCase, mock(ChatStreamUseCase.class, CALLS_REAL_METHODS), apiKeyLookupPort, quotaPort,
                mock(IpRateLimitPort.class), new TokenEstimator(12), cachePort, routingSource, metricsPort,
                requestLogPort, costModelPort, mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, new ChatCompletionDtoMapper(), Schedulers.immediate(),
                false, 0.94, TestSessionGates.unguarded(), GenAiTelemetryPort.NOOP, AuditExportPort.NOOP, PayloadLimitsPort.NONE);
        var store = new InMemoryIpAllowlistStore();
        store.save(KEY_ID, IpAllowlist.of(allowlist));
        controller.setIpAllowlist(store);
        controller.setClientIpResolver(new ClientIpResolver(List.of(trustedProxies)));
        return WebTestClient.bindToController(controller)
                .webFilter((exchange, chain) -> chain.filter(exchange.mutate()
                        .request(r -> r.remoteAddress(new InetSocketAddress(peer, 443))).build()))
                .build();
    }

    private static WebTestClient.ResponseSpec post(WebTestClient client, String forwardedFor) {
        var request = client.post().uri("/v1/chat/completions")
                .header("Authorization", "Bearer " + RAW_KEY)
                .contentType(MediaType.APPLICATION_JSON);
        if (forwardedFor != null) {
            request = request.header("X-Forwarded-For", forwardedFor);
        }
        return request.bodyValue(new ChatCompletionRequestDto("claude", List.of(new ChatMessageDto("user", "hi")), false, null, null, null))
                .exchange();
    }

    @Test
    void aRequestFromOutsideTheKeysAllowlistIsRefusedWith403BeforeQuotaOrProvider() {
        WebTestClient client = client(List.of("10.0.0.0/8"), "198.51.100.7");

        post(client, null).expectStatus().isForbidden()
                .expectBody().jsonPath("$.title").isEqualTo("ip_not_allowed");

        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void aRequestFromInsideTheKeysAllowlistIsServed() {
        post(client(List.of("10.0.0.0/8"), "10.1.2.3"), null).expectStatus().isOk();

        verify(chatCompletionUseCase).complete(any());
    }

    @Test
    void aKeyWithNoAllowlistIsServedFromAnyAddress() {
        post(client(List.of(), "198.51.100.7"), null).expectStatus().isOk();
    }

    @Test
    void behindATrustedProxyTheForwardedClientAddressIsChecked() {
        WebTestClient client = client(List.of("203.0.113.0/24"), "10.0.0.5", "10.0.0.0/8");

        post(client, "203.0.113.9").expectStatus().isOk();
        post(client, "198.51.100.7").expectStatus().isForbidden();
    }

    @Test
    void aForwardedHeaderFromAnUntrustedPeerIsNotBelieved() {
        post(client(List.of("203.0.113.0/24"), "198.51.100.7"), "203.0.113.9").expectStatus().isForbidden();
    }

    @Test
    void aRefusalIsCountedAndWrittenToTheRequestLogAgainstTheKey() {
        post(client(List.of("10.0.0.0/8"), "198.51.100.7"), null).expectStatus().isForbidden();

        verify(metricsPort).recordKeyRefusal("ip_not_allowed");
        ArgumentCaptor<com.aether.gateway.core.domain.RequestLogEntry> entry =
                ArgumentCaptor.forClass(com.aether.gateway.core.domain.RequestLogEntry.class);
        verify(requestLogPort).log(entry.capture());
        assertThat(entry.getValue().status()).isEqualTo("IP_NOT_ALLOWED");
        assertThat(entry.getValue().errorCode()).isEqualTo("ip_not_allowed");
        assertThat(entry.getValue().apiKeyId()).hasToString(KEY_ID);
    }

    @Test
    void theCallingKeyIdReachesTheProviderSoABringYourOwnKeyMappingCanApply() {
        post(client(List.of(), "203.0.113.9"), null).expectStatus().isOk();

        var dispatched = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase).complete(dispatched.capture());
        assertThat(dispatched.getValue().attribution().apiKeyId()).isEqualTo(KEY_ID);
    }
}
