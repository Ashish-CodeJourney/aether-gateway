package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.domain.ModelPricing;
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
import com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore;
import com.aether.gateway.quota.inmemory.InMemoryCustomerSpend;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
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

class ChatCompletionControllerCustomerBudgetTest {

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000109";
    private static final BigDecimal ONE_DOLLAR_PER_MILLION = BigDecimal.ONE;

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final InMemoryCustomerBudgetStore budgets = new InMemoryCustomerBudgetStore();
    private final InMemoryCustomerSpend spend = new InMemoryCustomerSpend();

    private WebTestClient client(CustomerBudgets customerBudgets) {
        when(apiKeyLookupPort.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        when(routingSource.routeFor("claude")).thenReturn(Optional.of(new RouteConfig(
                "claude", List.of(new ChainMember("anthropic-main", "claude-haiku-5-5", 100)),
                new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofMinutes(5), false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.of(
                new ModelPricing("anthropic-main", "claude-haiku-5-5", ONE_DOLLAR_PER_MILLION, ONE_DOLLAR_PER_MILLION)));
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(
                new ChatCompletionResponse("msg_1", "chat.completion", 1L, "claude-haiku-5-5",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "done"), "stop")), Usage.of(3, 2)),
                "anthropic-main", 1, List.of("anthropic-main")));
        var controller = new ChatCompletionController(
                chatCompletionUseCase, mock(ChatStreamUseCase.class, CALLS_REAL_METHODS), apiKeyLookupPort, quotaPort,
                mock(IpRateLimitPort.class), new TokenEstimator(12), cachePort, routingSource, mock(MetricsPort.class),
                mock(RequestLogPort.class), costModelPort, mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF, new ChatCompletionDtoMapper(), Schedulers.immediate(),
                false, 0.94, TestSessionGates.unguarded(), GenAiTelemetryPort.NOOP, AuditExportPort.NOOP, PayloadLimitsPort.NONE);
        budgets.save(KEY_ID, customerBudgets);
        controller.setCustomerBudgetStore(budgets);
        controller.setCustomerSpend(spend);
        return WebTestClient.bindToController(controller).build();
    }

    private static WebTestClient.ResponseSpec post(WebTestClient client, String customerId) {
        var request = client.post().uri("/v1/chat/completions")
                .header("Authorization", "Bearer " + RAW_KEY)
                .contentType(MediaType.APPLICATION_JSON);
        if (customerId != null) {
            request = request.header("X-Aether-Customer-Id", customerId);
        }
        return request.bodyValue(new ChatCompletionRequestDto("claude", List.of(new ChatMessageDto("user", "hi")), false, null, null, null))
                .exchange();
    }

    @Test
    void aCustomerOverItsBudgetIsRefusedWith429BeforeAnyProviderCallAndTheKeyQuotaIsReleased() {
        WebTestClient client = client(new CustomerBudgets(new BigDecimal("1.00"), Map.of()));
        spend.charge(KEY_ID, "acme", new BigDecimal("1.00"));

        post(client, "acme").expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.title").isEqualTo("customer_budget_exceeded");

        verify(chatCompletionUseCase, never()).complete(any());
        verify(quotaPort).reconcile(eq(KEY_ID), anyString(), eq(0L));
        verify(quotaPort).releaseConcurrencySlot(eq(KEY_ID), anyString());
    }

    @Test
    void oneCustomerHittingItsBudgetDoesNotBlockAnotherOnTheSameKey() {
        WebTestClient client = client(new CustomerBudgets(new BigDecimal("1.00"), Map.of()));
        spend.charge(KEY_ID, "acme", new BigDecimal("1.00"));

        post(client, "acme").expectStatus().isEqualTo(429);
        post(client, "globex").expectStatus().isOk();
    }

    @Test
    void anOverrideRaisesOneCustomersBudgetAboveTheDefault() {
        WebTestClient client = client(new CustomerBudgets(BigDecimal.ZERO, Map.of("acme", new BigDecimal("5"))));

        post(client, "acme").expectStatus().isOk();
        post(client, "globex").expectStatus().isEqualTo(429);
    }

    @Test
    void aServedRequestChargesItsActualCostToTheCustomer() {
        WebTestClient client = client(new CustomerBudgets(new BigDecimal("1.00"), Map.of()));

        post(client, "acme").expectStatus().isOk();

        assertThat(spend.spentThisMonth(KEY_ID, "acme")).isEqualByComparingTo("0.000005");
        assertThat(spend.reserve(KEY_ID, "acme", "probe", new BigDecimal("0.000005"), BigDecimal.ZERO)).isFalse();
    }

    @Test
    void requestsWithoutACustomerHeaderAreNeverLimitedByCustomerBudgets() {
        WebTestClient client = client(new CustomerBudgets(BigDecimal.ZERO, Map.of()));

        post(client, null).expectStatus().isOk();
    }
}
