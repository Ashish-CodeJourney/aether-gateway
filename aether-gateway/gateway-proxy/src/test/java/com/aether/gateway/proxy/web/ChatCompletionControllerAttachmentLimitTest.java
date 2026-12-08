package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.PromptVersion;
import com.aether.gateway.core.domain.ProviderResponse;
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
import com.aether.gateway.core.domain.AttachmentLimit;

/** An oversized attachment is refused with a 413 before quota, cache or any provider call. */
class ChatCompletionControllerAttachmentLimitTest {

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);

    private WebTestClient client(long maxBytes) {
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor(anyString())).thenReturn(Optional.of(new RouteConfig(
                "mock", List.of(new ChainMember("mock-primary", "mock", 100)),
                new RouteCacheConfig(true, OptionalDouble.of(0.95), Duration.ofMinutes(5), true))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        var controller = new ChatCompletionController(
                chatCompletionUseCase,
                mock(ChatStreamUseCase.class),
                mock(ApiKeyLookupPort.class),
                mock(QuotaPort.class),
                ipRateLimitPort,
                mock(TokenEstimator.class),
                cachePort,
                routingSource,
                mock(MetricsPort.class),
                mock(RequestLogPort.class),
                mock(CostModelPort.class),
                mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,
                new ChatCompletionDtoMapper(),
                Schedulers.immediate(),
                true,
                0.94,
                TestSessionGates.unguarded());
        WebTestClient client = WebTestClient.bindToController(controller).build();
        // Set after binding: binding injects the configured default through the @Autowired setter.
        controller.setAttachmentLimit(new AttachmentLimit(maxBytes));
        return client;
    }

    private static String imageRequest(int base64Chars) {
        return """
                {"model":"mock","messages":[{"role":"user","content":[
                  {"type":"text","text":"what is this?"},
                  {"type":"image_url","image_url":{"url":"data:image/png;base64,%s"}}]}]}
                """.formatted("A".repeat(base64Chars));
    }

    @Test
    void anOversizedAttachmentGetsA413BeforeAnyProviderCall() {
        client(10).post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(imageRequest(400))
                .exchange()
                .expectStatus().isEqualTo(413)
                .expectBody()
                .jsonPath("$.title").isEqualTo("attachments_too_large");

        verify(chatCompletionUseCase, never()).complete(any());
        verify(cachePort, never()).lookup(anyString(), any(), any(), anyBoolean());
    }

    @Test
    void anAttachmentWithinTheLimitReachesTheProviderIntact() {
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(new ChatCompletionResponse(
                "id-1", "chat.completion", 1L, "mock",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "a cat"), "stop")), Usage.of(5, 2))));

        client(1_000).post()
                .uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(imageRequest(400))
                .exchange()
                .expectStatus().isOk();

        ArgumentCaptor<ChatCompletionRequest> captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase).complete(captor.capture());
        assertThat(captor.getValue().messages().getFirst().attachments()).hasSize(1);
        assertThat(captor.getValue().messages().getFirst().attachments().getFirst().mediaType()).isEqualTo("image/png");
    }
}
