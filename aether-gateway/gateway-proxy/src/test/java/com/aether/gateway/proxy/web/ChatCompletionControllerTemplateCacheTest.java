package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.CacheTemplate;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.PromptVersion;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.optimise.OptimisationSettings;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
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
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Issue #112: which requests reach the cache with a template, so they are keyed on (template, variable part). */
class ChatCompletionControllerTemplateCacheTest {

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000112";

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final PromptRegistryPort promptRegistryPort = mock(PromptRegistryPort.class);

    private WebTestClient client(boolean routeTemplate, OptimisationSettings optimise, PiiPolicy pii) {
        when(apiKeyLookupPort.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        when(routingSource.routeFor("chat")).thenReturn(Optional.of(new RouteConfig(
                "chat", List.of(new ChainMember("mock-primary", "m", 100)),
                new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofMinutes(5), true, routeTemplate)).withOptimise(optimise)));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(promptRegistryPort.findByNameAndVersion("support", 3)).thenReturn(Optional.of(new PromptVersion(
                "prompt-7", "support", 3,
                List.of(new ChatMessage("system", "You are the Acme support bot."), new ChatMessage("user", "{{question}}")),
                Set.of("question"), null, Instant.now())));
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(
                new ChatCompletionResponse("msg_1", "chat.completion", 1L, "m",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "done"), "stop")), Usage.of(3, 2)),
                "mock-primary", 1, List.of("mock-primary")));
        var controller = new ChatCompletionController(
                chatCompletionUseCase, mock(ChatStreamUseCase.class, CALLS_REAL_METHODS), apiKeyLookupPort, quotaPort,
                mock(IpRateLimitPort.class), new TokenEstimator(12), cachePort, routingSource, mock(MetricsPort.class),
                mock(RequestLogPort.class), costModelPort, promptRegistryPort,
                keyId -> pii, new ChatCompletionDtoMapper(), Schedulers.immediate(),
                false, 0.94, TestSessionGates.unguarded(), GenAiTelemetryPort.NOOP, AuditExportPort.NOOP, PayloadLimitsPort.NONE);
        return WebTestClient.bindToController(controller).build();
    }

    private static WebTestClient.ResponseSpec postPrompt(WebTestClient client, String question) {
        return client.post().uri("/v1/chat/completions")
                .header("Authorization", "Bearer " + RAW_KEY)
                .header("X-Aether-Prompt", "support@3")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ChatCompletionRequestDto("chat", null, false, null, null, Map.of("question", question)))
                .exchange();
    }

    private static WebTestClient.ResponseSpec postMessages(WebTestClient client) {
        return client.post().uri("/v1/chat/completions")
                .header("Authorization", "Bearer " + RAW_KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ChatCompletionRequestDto("chat", List.of(
                        new ChatMessageDto("system", "You are   the Acme support bot."),
                        new ChatMessageDto("user", "Where is order 42?")), false, null, null, null))
                .exchange();
    }

    private ChatCompletionRequest lookedUp() {
        ArgumentCaptor<ChatCompletionRequest> captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(cachePort).lookup(anyString(), captor.capture(), any(), anyBoolean());
        return captor.getValue();
    }

    @Test
    void aRegisteredPromptIsCachedOnItsIdVersionAndVariables() {
        postPrompt(client(false, OptimisationSettings.OFF, PiiPolicy.OFF), "Where is order 42?").expectStatus().isOk();

        assertThat(lookedUp().cacheTemplate()).isEqualTo(CacheTemplate.registered("prompt-7", 3, Map.of("question", "Where is order 42?")));
    }

    @Test
    void aRouteWithCacheTemplateTreatsTheSystemPromptAsTheTemplate() {
        postMessages(client(true, OptimisationSettings.OFF, PiiPolicy.OFF)).expectStatus().isOk();

        assertThat(lookedUp().cacheTemplate()).isEqualTo(CacheTemplate.SYSTEM_PROMPT);
    }

    @Test
    void plainMessagesOnAnOrdinaryRouteAreCachedOnTheirFullText() {
        postMessages(client(false, OptimisationSettings.OFF, PiiPolicy.OFF)).expectStatus().isOk();

        assertThat(lookedUp().cacheTemplate()).isNull();
    }

    @Test
    void theTemplateSurvivesPromptOptimisation() {
        postPrompt(client(false, new OptimisationSettings(256, true, false, null), PiiPolicy.OFF), "Where is order 42?").expectStatus().isOk();

        assertThat(lookedUp().cacheTemplate()).isInstanceOf(CacheTemplate.Registered.class);
    }

    @Test
    void aRequestWhosePiiWasRedactedFallsBackToItsFullTextKey() {
        postPrompt(client(false, OptimisationSettings.OFF, PiiPolicy.of(PiiMode.REDACT)), "Email ann@example.com about order 42")
                .expectStatus().isOk();

        assertThat(lookedUp().cacheTemplate()).isNull();
    }

    @Test
    void aRequestWithoutPiiKeepsItsTemplateUnderAPiiPolicy() {
        postPrompt(client(false, OptimisationSettings.OFF, PiiPolicy.of(PiiMode.REDACT)), "Where is order 42?").expectStatus().isOk();

        assertThat(lookedUp().cacheTemplate()).isInstanceOf(CacheTemplate.Registered.class);
    }
}
