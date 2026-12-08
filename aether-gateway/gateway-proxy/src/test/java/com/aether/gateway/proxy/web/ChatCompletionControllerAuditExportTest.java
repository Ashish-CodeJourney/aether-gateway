package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.audit.RequestContent;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ChatCompletionControllerAuditExportTest {

    private record Exported(RequestLogEntry entry, RequestContent content) {
    }

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, CALLS_REAL_METHODS);
    private final IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final List<Exported> exported = new CopyOnWriteArrayList<>();

    private WebTestClient client() {
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor("claude")).thenReturn(Optional.of(new RouteConfig(
                "claude", List.of(new ChainMember("anthropic-main", "claude-haiku-5-5", 100)),
                new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofMinutes(5), false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        AuditExportPort audit = (entry, content) -> exported.add(new Exported(entry, content));
        var controller = new ChatCompletionController(
                chatCompletionUseCase, mock(ChatStreamUseCase.class, CALLS_REAL_METHODS), mock(ApiKeyLookupPort.class), mock(QuotaPort.class),
                ipRateLimitPort, mock(TokenEstimator.class), cachePort, routingSource, mock(MetricsPort.class),
                mock(RequestLogPort.class), costModelPort, mock(PromptRegistryPort.class), keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,
                new ChatCompletionDtoMapper(), Schedulers.immediate(), true, 0.94, TestSessionGates.unguarded(),
                GenAiTelemetryPort.NOOP, audit);
        return WebTestClient.bindToController(controller).build();
    }

    private void post() {
        client().post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ChatCompletionRequestDto("claude", List.of(new ChatMessageDto("user", "hello")), false, 0.3, null, null,
                        null, null, null, 256, null, null, null, null, null))
                .exchange()
                .expectBody(String.class)
                .returnResult();
    }

    @Test
    void exportsTheLoggedRequestWithItsPromptAndResponse() {
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(
                new ChatCompletionResponse("msg_1", "chat.completion", 1L, "claude-haiku-5-5",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi back"), "stop")), Usage.of(3, 2)),
                "anthropic-main", 1, List.of("anthropic-main")));

        post();

        assertThat(exported).singleElement().satisfies(export -> {
            assertThat(export.entry().routeAlias()).isEqualTo("claude");
            assertThat(export.entry().provider()).isEqualTo("anthropic-main");
            assertThat(export.entry().status()).isEqualTo("OK");
            assertThat(export.content().prompt()).isEqualTo("user: hello");
            assertThat(export.content().response()).isEqualTo("hi back");
        });
    }

    @Test
    void exportsFailedRequestsWithoutAResponse() {
        when(chatCompletionUseCase.complete(any())).thenReturn(
                new ProviderResponse.ProviderError("upstream_error", "boom", 502, true, 1, List.of("anthropic-main")));

        post();

        assertThat(exported).singleElement().satisfies(export -> {
            assertThat(export.entry().status()).isEqualTo("FAILED");
            assertThat(export.content().response()).isNull();
        });
    }
}
