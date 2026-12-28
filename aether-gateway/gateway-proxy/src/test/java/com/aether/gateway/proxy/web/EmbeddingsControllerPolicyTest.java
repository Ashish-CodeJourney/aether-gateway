package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.domain.policy.PolicyEffect;
import com.aether.gateway.core.domain.policy.PolicyMatch;
import com.aether.gateway.core.domain.policy.PolicyRule;
import com.aether.gateway.core.domain.policy.PolicySet;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmbeddingsControllerPolicyTest {

    private static final String KEY_ID = "3f0e6c1e-8a43-4c55-9d0e-0b6f1a2b3c4d";
    private static final PolicyRule EU_ONLY = new PolicyRule("eu-residency",
            PolicyMatch.builder().keyTags(Set.of("data:eu")).regionsNotIn(Set.of("eu")).build(),
            PolicyEffect.DENY, "EU keys must stay on EU providers");

    private final EmbeddingUseCase embeddingUseCase = mock(EmbeddingUseCase.class);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final RoutingSource routingSource = mock(RoutingSource.class);

    private WebTestClient client(List<String> keyTags, PolicySet policies) {
        var key = new ApiKeyContext(KEY_ID, 10, 5, 10_000_000L, null, keyTags);
        when(apiKeyLookupPort.findByRawKey("aeth_real")).thenReturn(Optional.of(key));
        when(quotaPort.checkAndReserve(eq(key), anyString(), anyLong())).thenReturn(new QuotaDecision.Allowed("req-1", 9_000_000, false));
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(routingSource.routeFor("embed")).thenReturn(Optional.of(new RouteConfig("embed", List.of(new ChainMember("openai", "te-3", null)))));
        when(embeddingUseCase.embed(any())).thenReturn(new EmbeddingOutcome.Success(
                new EmbeddingResponse("e", List.of(new Embedding(0, List.of(0.5f))), 3), "p", "e", 1, List.of()));
        var controller = new EmbeddingsController(
                embeddingUseCase,
                new RequestAdmission(apiKeyLookupPort, quotaPort, mock(IpRateLimitPort.class), false),
                keyId -> PiiPolicy.OFF,
                metricsPort, mock(RequestLogPort.class), costModelPort, Schedulers.immediate(),
                com.aether.gateway.core.port.GenAiTelemetryPort.NOOP);
        controller.setPolicies(() -> policies, routingSource);
        return WebTestClient.bindToController(controller).build();
    }

    private static WebTestClient.ResponseSpec post(WebTestClient client) {
        return client.post().uri("/v1/embeddings")
                .header("Authorization", "Bearer aeth_real")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\": \"embed\", \"input\": [\"hello\"]}")
                .exchange();
    }

    @Test
    void aDeniedEmbeddingRequestGets403WithTheRuleAndReleasesItsQuota() {
        post(client(List.of("data:eu"), new PolicySet(List.of(EU_ONLY), false, Map.of("openai", "us"))))
                .expectStatus().isForbidden()
                .expectHeader().valueEquals("X-Aether-Policy-Rule", "eu-residency")
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("policy_denied");

        verify(embeddingUseCase, never()).embed(any());
        verify(quotaPort).releaseConcurrencySlot(eq(KEY_ID), eq("req-1"));
        verify(metricsPort).recordPolicyMatch("eu-residency", "deny");
    }

    @Test
    void aKeyTheRuleDoesNotCoverIsServed() {
        post(client(List.of("data:us"), new PolicySet(List.of(EU_ONLY), false, Map.of("openai", "us"))))
                .expectStatus().isOk();
    }

    @Test
    void dryRunServesTheRequestAndNamesTheRule() {
        post(client(List.of("data:eu"), new PolicySet(List.of(EU_ONLY), true, Map.of("openai", "us"))))
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Policy-Dry-Run", "eu-residency");
    }
}
