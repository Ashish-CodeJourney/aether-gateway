package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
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
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerPayloadLimitsTest {

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000035";
    private static final String OLD_RESULT = "o".repeat(400);

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);

    private WebTestClient client(PayloadLimits keyLimits) {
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
        PayloadLimitsPort limits = keyId -> KEY_ID.equals(keyId) ? keyLimits : PayloadLimits.NONE;
        var controller = new ChatCompletionController(
                chatCompletionUseCase, mock(ChatStreamUseCase.class, CALLS_REAL_METHODS), apiKeyLookupPort, quotaPort,
                mock(IpRateLimitPort.class), new TokenEstimator(12), cachePort, routingSource, metricsPort,
                mock(RequestLogPort.class), costModelPort, mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, new ChatCompletionDtoMapper(), Schedulers.immediate(),
                false, 0.94, TestSessionGates.unguarded(), GenAiTelemetryPort.NOOP, AuditExportPort.NOOP, limits);
        return WebTestClient.bindToController(controller).build();
    }

    private static ChatCompletionRequestDto agentConversation() {
        return new ChatCompletionRequestDto("claude", List.of(
                new ChatMessageDto("user", "read the log"),
                new ChatMessageDto("assistant", "", List.of(new ToolCallDto(null, "c1", "function", new FunctionCallDto("read", "{}"))), null),
                new ChatMessageDto("tool", OLD_RESULT, null, "c1"),
                new ChatMessageDto("user", "now summarise it")), false, null, null, null);
    }

    private WebTestClient.ResponseSpec post(WebTestClient client) {
        return client.post().uri("/v1/chat/completions")
                .header("Authorization", "Bearer " + RAW_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(agentConversation())
                .exchange();
    }

    @Test
    void aToolResultOverTheKeyLimitIsRejectedWith413BeforeAnyQuotaIsReserved() {
        WebTestClient client = client(new PayloadLimits(100, null, PayloadLimits.OverLimitAction.REJECT, 0));

        post(client).expectStatus().isEqualTo(413)
                .expectBody().jsonPath("$.title").isEqualTo("tool_result_too_large");

        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void trimModeForwardsOlderToolResultsAsPlaceholdersAndReportsTheTrimmedBytes() {
        WebTestClient client = client(new PayloadLimits(100, null, PayloadLimits.OverLimitAction.TRIM, 1));
        long expectedTrimmed = OLD_RESULT.length() - PayloadLimits.placeholderFor(OLD_RESULT.length()).length();

        post(client).expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Trimmed-Bytes", String.valueOf(expectedTrimmed));

        ArgumentCaptor<ChatCompletionRequest> forwarded = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase).complete(forwarded.capture());
        assertThat(forwarded.getValue().messages().get(2).content()).isEqualTo(PayloadLimits.placeholderFor(OLD_RESULT.length()));
        verify(metricsPort).recordPayloadTrimmed(expectedTrimmed);
    }

    @Test
    void theCacheKeyIsComputedFromTheTrimmedRequest() {
        WebTestClient client = client(new PayloadLimits(null, null, PayloadLimits.OverLimitAction.TRIM, 1));

        post(client).expectStatus().isOk();

        ArgumentCaptor<ChatCompletionRequest> looked = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(cachePort).lookup(anyString(), looked.capture(), any(), anyBoolean());
        assertThat(looked.getValue().messages().get(2).content()).isEqualTo(PayloadLimits.placeholderFor(OLD_RESULT.length()));
    }

    @Test
    void nothingTrimmedMeansNoTrimHeader() {
        WebTestClient client = client(PayloadLimits.NONE);

        post(client).expectStatus().isOk().expectHeader().doesNotExist("X-Aether-Trimmed-Bytes");
    }
}
