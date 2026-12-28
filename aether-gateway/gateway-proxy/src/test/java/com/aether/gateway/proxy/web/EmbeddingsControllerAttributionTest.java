package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore;
import com.aether.gateway.quota.inmemory.InMemoryCustomerSpend;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmbeddingsControllerAttributionTest {

    private static final String RAW_KEY = "sk-embed";
    private static final String KEY_ID = "3f0e6c1e-8a43-4c55-9d0e-0b6f1a2b0109";

    private final EmbeddingUseCase embeddingUseCase = mock(EmbeddingUseCase.class);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final InMemoryCustomerBudgetStore budgets = new InMemoryCustomerBudgetStore();
    private final InMemoryCustomerSpend spend = new InMemoryCustomerSpend();

    private WebTestClient client() {
        when(apiKeyLookupPort.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        when(embeddingUseCase.embed(any())).thenReturn(new EmbeddingOutcome.Success(
                new EmbeddingResponse("upstream-embed", List.of(new Embedding(0, List.of(0.1f))), 1_000_000),
                "primary", "upstream-embed", 1, List.of("primary")));
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.of(
                new ModelPricing("primary", "upstream-embed", new BigDecimal("0.02"), BigDecimal.ZERO)));
        var admission = new RequestAdmission(apiKeyLookupPort, quotaPort, mock(IpRateLimitPort.class), false);
        admission.setCustomerBudgetStore(budgets);
        admission.setCustomerSpend(spend);
        var controller = new EmbeddingsController(
                embeddingUseCase, admission, keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,
                metricsPort, requestLogPort, costModelPort, Schedulers.immediate(), operation -> { });
        return WebTestClient.bindToController(controller).build();
    }

    private static WebTestClient.ResponseSpec post(WebTestClient client, String customer, String feature) {
        var request = client.post().uri("/v1/embeddings")
                .header("Authorization", "Bearer " + RAW_KEY)
                .contentType(MediaType.APPLICATION_JSON);
        if (customer != null) {
            request = request.header("X-Aether-Customer-Id", customer);
        }
        if (feature != null) {
            request = request.header("X-Aether-Feature-Id", feature);
        }
        return request.bodyValue("""
                {"model": "embed", "input": "hello"}
                """).exchange();
    }

    private RequestLogEntry loggedEntry() {
        var captor = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort).log(captor.capture());
        return captor.getValue();
    }

    @Test
    void theRequestLogCarriesTheCustomerAndFeature() {
        post(client(), "acme", "search").expectStatus().isOk();

        RequestLogEntry entry = loggedEntry();
        assertThat(entry.customerId()).isEqualTo("acme");
        assertThat(entry.featureId()).isEqualTo("search");
        verify(metricsPort).recordFeatureRequest(eq("search"), eq(0.02));
    }

    @Test
    void anInvalidAttributionHeaderIsRefusedWith400BeforeAnyProviderCall() {
        post(client(), "not valid!", null).expectStatus().isBadRequest()
                .expectBody().jsonPath("$.error.code").isEqualTo("invalid_attribution");

        verify(embeddingUseCase, never()).embed(any());
    }

    @Test
    void aCustomerOverItsBudgetIsRefusedWith429AndAnotherCustomerIsServed() {
        WebTestClient client = client();
        budgets.save(KEY_ID, new CustomerBudgets(new BigDecimal("1"), Map.of()));
        spend.charge(KEY_ID, "acme", new BigDecimal("1"));

        post(client, "acme", null).expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.error.code").isEqualTo("customer_budget_exceeded");
        post(client, "globex", null).expectStatus().isOk();

        assertThat(spend.spentThisMonth(KEY_ID, "globex")).isEqualByComparingTo("0.02");
    }
}
