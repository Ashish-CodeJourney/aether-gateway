package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.policy.ForcedParameters;
import org.mockito.ArgumentCaptor;
import java.util.Map;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.domain.policy.PolicyEffect;
import com.aether.gateway.core.domain.policy.PolicyMatch;
import com.aether.gateway.core.domain.policy.PolicyRule;
import com.aether.gateway.core.domain.policy.PolicySet;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.List;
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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerPolicyTest {

    private static final String KEY_ID = "5a1b2c3d-0000-4c55-9d0e-0b6f1a2b3c4d";
    private static final PolicyRule TEMPERATURE_CAP = new PolicyRule("temperature-cap",
            new PolicyMatch(Set.of("team:research"), Set.of(), Set.of(), 1.2), PolicyEffect.DENY, "temperature above 1.2 is not allowed");

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final TokenEstimator tokenEstimator = mock(TokenEstimator.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);

    private WebTestClient client(List<String> keyTags, PolicySet policies) {
        var key = new ApiKeyContext(KEY_ID, 10, 5, 10_000_000L, null, keyTags);
        when(apiKeyLookupPort.findByRawKey("aeth_real")).thenReturn(Optional.of(key));
        when(tokenEstimator.estimatePessimisticTotal(any())).thenReturn(50L);
        when(quotaPort.checkAndReserve(eq(key), anyString(), anyLong())).thenReturn(new QuotaDecision.Allowed("req-1", 9_000_000, false));
        when(routingSource.routeFor("mock")).thenReturn(Optional.of(new RouteConfig(
                "mock", List.of(new ChainMember("openai", "gpt-4o", null), new ChainMember("bedrock-eu", "claude", null)),
                new RouteCacheConfig(false, OptionalDouble.empty(), Duration.ofMinutes(5), false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(new ChatCompletionResponse(
                "r1", "chat.completion", 1, "mock",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Hi."), "stop")), Usage.of(5, 5))));
        var controller = new ChatCompletionController(
                chatCompletionUseCase, mock(ChatStreamUseCase.class), apiKeyLookupPort, quotaPort, mock(IpRateLimitPort.class), tokenEstimator,
                cachePort, routingSource, metricsPort, mock(RequestLogPort.class), costModelPort, mock(PromptRegistryPort.class),
                keyId -> PiiPolicy.OFF, new ChatCompletionDtoMapper(), Schedulers.immediate(), false, 0.94, TestSessionGates.unguarded());
        controller.setPolicies(() -> policies);
        return WebTestClient.bindToController(controller).build();
    }

    private static WebTestClient.ResponseSpec send(WebTestClient client, double temperature) {
        return client.post().uri("/v1/chat/completions")
                .header("Authorization", "Bearer aeth_real")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ChatCompletionRequestDto("mock", List.of(new ChatMessageDto("user", "Hello")), false, temperature, null, null))
                .exchange();
    }

    @Test
    void aDeniedRequestGets403WithTheRuleIdAndReasonAndNeverReachesQuotaOrAProvider() {
        send(client(List.of("team:research"), new PolicySet(List.of(TEMPERATURE_CAP), false)), 1.5)
                .expectStatus().isForbidden()
                .expectHeader().valueEquals("X-Aether-Policy-Rule", "temperature-cap")
                .expectBody()
                .jsonPath("$.title").isEqualTo("policy_denied")
                .jsonPath("$.detail").value(detail -> assertThat(detail.toString())
                        .contains("temperature-cap")
                        .contains("temperature above 1.2 is not allowed"));

        verify(chatCompletionUseCase, never()).complete(any());
        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
    }

    @Test
    void aKeyWithoutTheTagIsNotAffected() {
        send(client(List.of("team:sales"), new PolicySet(List.of(TEMPERATURE_CAP), false)), 1.5)
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Policy-Rule");
    }

    @Test
    void dryRunLetsTheRequestThroughAndNamesTheRuleThatWouldHaveDenied() {
        send(client(List.of("team:research"), new PolicySet(List.of(TEMPERATURE_CAP), true)), 1.5)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Policy-Dry-Run", "temperature-cap");

        verify(chatCompletionUseCase).complete(any());
    }

    @Test
    void withoutPoliciesConfiguredEveryRequestPasses() {
        send(client(List.of("team:research"), PolicySet.EMPTY), 1.9)
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Policy-Dry-Run");
    }

    @Test
    void aRouteThatCanReachAProviderOutsideTheKeysRegionIsDeniedAndCounted() {
        var residency = new PolicyRule("eu-residency",
                PolicyMatch.builder().keyTags(Set.of("data:eu")).regionsNotIn(Set.of("eu")).build(),
                PolicyEffect.DENY, "EU keys must stay on EU providers");
        var policies = new PolicySet(List.of(residency), false, Map.of("bedrock-eu", "eu", "openai", "us"));

        send(client(List.of("data:eu"), policies), 0.5)
                .expectStatus().isForbidden()
                .expectHeader().valueEquals("X-Aether-Policy-Rule", "eu-residency");

        verify(metricsPort).recordPolicyMatch("eu-residency", "deny");
        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void forceRulesOverrideRequestParametersBeforeDispatch() {
        var cap = new PolicyRule("cap", PolicyMatch.builder().providers(Set.of("openai")).build(), PolicyEffect.FORCE, null,
                new ForcedParameters(0.3, 256, 0.8));

        send(client(List.of(), new PolicySet(List.of(cap), false)), 1.5)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Policy-Forced", "cap");

        var dispatched = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase).complete(dispatched.capture());
        assertThat(dispatched.getValue().temperature()).isEqualTo(0.3);
        assertThat(dispatched.getValue().options().maxTokens()).isEqualTo(256);
        assertThat(dispatched.getValue().options().topP()).isEqualTo(0.8);
        verify(metricsPort).recordPolicyMatch("cap", "force");
    }

    @Test
    void dryRunMatchesAreCounted() {
        send(client(List.of("team:research"), new PolicySet(List.of(TEMPERATURE_CAP), true)), 1.5).expectStatus().isOk();

        verify(metricsPort).recordPolicyMatch("temperature-cap", "would_deny");
    }
}
