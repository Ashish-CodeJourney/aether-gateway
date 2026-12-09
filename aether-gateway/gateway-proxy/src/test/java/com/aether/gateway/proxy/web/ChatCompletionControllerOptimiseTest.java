package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.optimise.OptimisationSettings;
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
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerOptimiseTest {

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000113";

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);

    private WebTestClient client(OptimisationSettings optimise) {
        when(apiKeyLookupPort.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        when(routingSource.routeFor("chat")).thenReturn(Optional.of(new RouteConfig(
                "chat", List.of(new ChainMember("mock-primary", "m", 100)),
                new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofMinutes(5), false)).withOptimise(optimise)));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(
                new ChatCompletionResponse("msg_1", "chat.completion", 1L, "m",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "done"), "stop")), Usage.of(3, 2)),
                "mock-primary", 1, List.of("mock-primary")));
        var controller = new ChatCompletionController(
                chatCompletionUseCase, mock(ChatStreamUseCase.class, CALLS_REAL_METHODS), apiKeyLookupPort, quotaPort,
                mock(IpRateLimitPort.class), new TokenEstimator(12), cachePort, routingSource, metricsPort,
                mock(RequestLogPort.class), costModelPort, mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, new ChatCompletionDtoMapper(), Schedulers.immediate(),
                false, 0.94, TestSessionGates.unguarded(), GenAiTelemetryPort.NOOP, AuditExportPort.NOOP, PayloadLimitsPort.NONE);
        return WebTestClient.bindToController(controller).build();
    }

    private static ChatCompletionRequestDto conversation() {
        return new ChatCompletionRequestDto("chat", List.of(
                new ChatMessageDto("system", "be   brief"),
                new ChatMessageDto("user", "explain   this:\n```\nx  =  1\n```")), false, null, null, null);
    }

    private WebTestClient.ResponseSpec post(WebTestClient client) {
        return client.post().uri("/v1/chat/completions")
                .header("Authorization", "Bearer " + RAW_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(conversation())
                .exchange();
    }

    private ChatCompletionRequest forwarded() {
        ArgumentCaptor<ChatCompletionRequest> captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase).complete(captor.capture());
        return captor.getValue();
    }

    @Test
    void withEverythingOffTheRequestIsForwardedAsBeforeWithNoOptimisationsHeader() {
        post(client(OptimisationSettings.OFF)).expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Optimisations");

        ChatCompletionRequest sent = forwarded();
        assertThat(sent.options().maxTokens()).isNull();
        assertThat(sent.messages()).extracting(ChatMessage::content)
                .containsExactly("be   brief", "explain   this:\n```\nx  =  1\n```");
        verify(metricsPort, never()).recordOptimisation(anyString(), anyLong());
    }

    @Test
    void appliedStepsAreReportedInTheHeaderAndForwardedToTheProvider() {
        post(client(new OptimisationSettings(256, true, false, null))).expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Optimisations", "output_cap,whitespace");

        ChatCompletionRequest sent = forwarded();
        assertThat(sent.options().maxTokens()).isEqualTo(256);
        assertThat(sent.messages()).extracting(ChatMessage::content)
                .containsExactly("be brief", "explain this:\n```\nx  =  1\n```");
        verify(metricsPort).recordOptimisation(eq("output_cap"), eq(0L));
        verify(metricsPort).recordOptimisation(eq("whitespace"), anyLong());
    }

    @Test
    void theCacheKeyIsComputedFromTheOptimisedRequest() {
        post(client(new OptimisationSettings(null, true, false, null))).expectStatus().isOk();

        ArgumentCaptor<ChatCompletionRequest> looked = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(cachePort).lookup(anyString(), looked.capture(), any(), anyBoolean());
        assertThat(looked.getValue().messages().getFirst().content()).isEqualTo("be brief");
    }
}
