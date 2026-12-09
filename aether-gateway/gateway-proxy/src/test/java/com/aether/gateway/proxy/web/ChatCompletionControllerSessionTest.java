package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.SessionAdmission;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionRejection;
import com.aether.gateway.core.domain.SessionTotals;
import com.aether.gateway.core.domain.TokenEstimator;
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
import com.aether.gateway.core.port.SessionGuardPort;
import com.aether.gateway.quota.inmemory.InMemorySessionGuard;
import com.aether.gateway.quota.inmemory.InMemorySessionLimits;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerSessionTest {

    private static final String RAW_KEY = "sk-test";
    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000001";

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ChatStreamUseCase chatStreamUseCase = mock(ChatStreamUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final InMemorySessionLimits sessionLimits = new InMemorySessionLimits();

    private WebTestClient client() {
        return client(new InMemorySessionGuard(InstantSource.system()));
    }

    private WebTestClient client(SessionGuardPort guard) {
        when(apiKeyLookupPort.findByRawKey(RAW_KEY)).thenReturn(Optional.of(new ApiKeyContext(KEY_ID, null, null, null)));
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        when(routingSource.routeFor("claude")).thenReturn(Optional.of(new RouteConfig(
                "claude", List.of(new ChainMember("anthropic-main", "claude-haiku-5-5", 100)),
                new RouteCacheConfig(false, OptionalDouble.empty(), Duration.ofMinutes(5), false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(costModelPort.pricingFor("anthropic-main", "claude-haiku-5-5")).thenReturn(Optional.of(new ModelPricing(
                "anthropic-main", "claude-haiku-5-5", new BigDecimal("0.10"), new BigDecimal("0.50"))));
        when(chatCompletionUseCase.complete(any())).thenReturn(new ProviderResponse.Completion(
                new ChatCompletionResponse("msg_1", "chat.completion", 1L, "claude-haiku-5-5",
                        List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi"), "stop")),
                        Usage.of(1_000_000, 1_000_000)),
                "anthropic-main", 1, List.of("anthropic-main")));
        var controller = new ChatCompletionController(
                chatCompletionUseCase, chatStreamUseCase, apiKeyLookupPort, quotaPort, mock(IpRateLimitPort.class),
                new TokenEstimator(12), cachePort, routingSource, metricsPort, requestLogPort, costModelPort,
                mock(PromptRegistryPort.class), keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,  new ChatCompletionDtoMapper(), Schedulers.immediate(), false, 0.94,
                new SessionGate(guard, sessionLimits, new ToolArgumentsCanonicalizer(), metricsPort, 3));
        return WebTestClient.bindToController(controller).build();
    }

    private static ChatCompletionRequestDto request(List<ChatMessageDto> messages, boolean stream) {
        return new ChatCompletionRequestDto("claude", messages, stream, null, null, null);
    }

    private static ChatCompletionRequestDto userTurn() {
        return request(List.of(new ChatMessageDto("user", "hi")), false);
    }

    private static ChatMessageDto assistantCallingSearch(String id, String argumentsJson) {
        return new ChatMessageDto("assistant", "", List.of(new ToolCallDto(null, id, "function", new FunctionCallDto("search", argumentsJson))), null);
    }

    private static ChatCompletionRequestDto agentTurnRepeatingSearch(int times) {
        Stream<ChatMessageDto> calls = IntStream.range(0, times)
                .boxed()
                .flatMap(i -> Stream.of(
                        assistantCallingSearch("c" + i, i % 2 == 0 ? "{\"q\":\"x\",\"n\":1}" : "{\"n\":1, \"q\":\"x\"}"),
                        new ChatMessageDto("tool", "nothing", null, "c" + i)));
        return request(Stream.concat(Stream.of(new ChatMessageDto("user", "find x")), calls).toList(), false);
    }

    private WebTestClient.ResponseSpec send(WebTestClient client, ChatCompletionRequestDto body, Map<String, String> headers) {
        return client.post()
                .uri("/v1/chat/completions")
                .header("Authorization", "Bearer " + RAW_KEY)
                .headers(h -> headers.forEach(h::add))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchange();
    }

    private RequestLogEntry lastLogged(int expectedCount) {
        var entries = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort, times(expectedCount)).log(entries.capture());
        return entries.getValue();
    }

    @Test
    void aRequestWithoutASessionCarriesNoSessionCostAndLogsNoSession() {
        send(client(), userTurn(), Map.of())
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Session-Cost-USD");

        assertThat(lastLogged(1).sessionId()).isNull();
    }

    @Test
    void eachTurnReportsTheSessionsRunningCost() {
        WebTestClient client = client();
        Map<String, String> session = Map.of("X-Aether-Session-Id", "run-1");

        send(client, userTurn(), session).expectStatus().isOk().expectHeader().valueEquals("X-Aether-Session-Cost-USD", "0.60");
        send(client, userTurn(), session).expectStatus().isOk().expectHeader().valueEquals("X-Aether-Session-Cost-USD", "1.20");
    }

    @Test
    void theSessionAndTheIncomingToolCallNamesAreLogged() {
        send(client(), agentTurnRepeatingSearch(2), Map.of("X-Aether-Session-Id", "run-1")).expectStatus().isOk();

        RequestLogEntry logged = lastLogged(1);
        assertThat(logged.sessionId()).isEqualTo("run-1");
        assertThat(logged.toolCalls()).containsExactly("search", "search");
    }

    @Test
    void aMalformedSessionIdIsABadRequestAndReservesNoQuota() {
        send(client(), userTurn(), Map.of("X-Aether-Session-Id", "has space"))
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.title").isEqualTo("invalid_session_id");

        verify(quotaPort, never()).checkAndReserve(any(), anyString(), anyLong());
    }

    @Test
    void aSessionAtItsTurnCapIsRejectedWithItsOwnErrorCodeAndReservesNoQuota() {
        sessionLimits.update(KEY_ID, new SessionLimits(null, 1L, null, null));
        WebTestClient client = client();
        Map<String, String> session = Map.of("X-Aether-Session-Id", "run-1");
        send(client, userTurn(), session).expectStatus().isOk();

        send(client, userTurn(), session)
                .expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.title").isEqualTo("session_turn_limit");

        verify(quotaPort, times(1)).checkAndReserve(any(), anyString(), anyLong());
        verify(metricsPort).sessionRejected("session_turn_limit");
        assertThat(lastLogged(2).errorCode()).isEqualTo("session_turn_limit");
    }

    @Test
    void aTurnRefusedByTheMonthlyQuotaDoesNotUseUpASessionTurn() {
        sessionLimits.update(KEY_ID, new SessionLimits(null, 1L, null, null));
        WebTestClient client = client();
        when(quotaPort.checkAndReserve(any(), anyString(), anyLong()))
                .thenReturn(new QuotaDecision.Rejected("monthly_budget_exhausted", 0))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), Long.MAX_VALUE, false));
        Map<String, String> session = Map.of("X-Aether-Session-Id", "run-quota");
        send(client, userTurn(), session).expectStatus().isEqualTo(429);

        send(client, userTurn(), session).expectStatus().isOk();
    }

    @Test
    void aSessionOverItsSpendCapIsRejectedAsABudgetBreach() {
        sessionLimits.update(KEY_ID, new SessionLimits(new BigDecimal("0.50"), null, null, null));
        WebTestClient client = client();
        Map<String, String> session = Map.of("X-Aether-Session-Id", "run-1");
        send(client, userTurn(), session).expectStatus().isOk();

        send(client, userTurn(), session)
                .expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.title").isEqualTo("session_budget_exceeded");
    }

    @Test
    void theSameToolCallRepeatedAcrossTheConversationIsALoop() {
        send(client(), agentTurnRepeatingSearch(3), Map.of("X-Aether-Session-Id", "run-1"))
                .expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.title").isEqualTo("tool_loop_detected");

        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void anUnreachableSessionStoreFailsClosed() {
        SessionGuardPort down = mock(SessionGuardPort.class);
        when(down.admit(any(), any(), any()))
                .thenReturn(new SessionAdmission.Rejected(SessionRejection.STORE_UNAVAILABLE, SessionTotals.EMPTY));

        send(client(down), userTurn(), Map.of("X-Aether-Session-Id", "run-1"))
                .expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.title").isEqualTo("session_store_unavailable");

        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void aStreamedTurnAddsItsCostToTheSessionWhenTheStreamEnds() {
        var chunks = Flux.just(
                new ProviderResponse.StreamChunk("s", 0, "hi", false, List.of(), null),
                new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop", Usage.of(1_000_000, 1_000_000)));
        when(chatStreamUseCase.stream(any())).thenReturn(JdkFlowAdapter.publisherToFlowPublisher(chunks));
        WebTestClient client = client();
        Map<String, String> session = Map.of("X-Aether-Session-Id", "run-1");
        send(client, request(List.of(new ChatMessageDto("user", "hi")), true), session)
                .expectStatus().isOk()
                .returnResult(String.class).getResponseBody().blockLast(Duration.ofSeconds(5));

        send(client, userTurn(), session).expectHeader().valueEquals("X-Aether-Session-Cost-USD", "1.20");
    }

    private static String streamedBody(WebTestClient.ResponseSpec response) {
        return String.join("\n", response.expectStatus().isOk()
                .returnResult(String.class).getResponseBody().collectList().block(Duration.ofSeconds(5)));
    }

    @Test
    void aStreamedTurnEndsWithItsCostTheSessionsRunningCostAndTheProviderCacheTokensBeforeDone() {
        var chunks = Flux.just(
                new ProviderResponse.StreamChunk("s", 0, "hi", false, List.of(), null),
                new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop", Usage.withCache(800_000, 1_000_000, 150_000, 50_000)));
        when(chatStreamUseCase.stream(any())).thenReturn(JdkFlowAdapter.publisherToFlowPublisher(chunks));
        WebTestClient client = client();
        Map<String, String> session = Map.of("X-Aether-Session-Id", "run-1");
        send(client, userTurn(), session).expectStatus().isOk();

        String body = streamedBody(send(client, request(List.of(new ChatMessageDto("user", "hi")), true), session));

        assertThat(body).contains("\"aether\":{\"cost_usd\":0.600,\"session_cost_usd\":1.200,"
                + "\"provider_cache_read_tokens\":50000,\"provider_cache_write_tokens\":150000}");
        assertThat(body.indexOf("\"aether\"")).isLessThan(body.indexOf("[DONE]"));
    }

    @Test
    void theStreamedCostSummaryRepeatsTheProvidersUsageSoSdkSnapshotsKeepIt() {
        var chunks = Flux.just(
                new ProviderResponse.StreamChunk("s", 0, "hi", false, List.of(), null),
                new ProviderResponse.StreamChunk("s", 1, "", true, List.of(), "stop", Usage.of(1_000_000, 1_000_000)));
        when(chatStreamUseCase.stream(any())).thenReturn(JdkFlowAdapter.publisherToFlowPublisher(chunks));

        String body = streamedBody(send(client(), request(List.of(new ChatMessageDto("user", "hi")), true), Map.of()));
        String summary = body.lines().filter(line -> line.contains("\"aether\"")).findFirst().orElseThrow();

        assertThat(summary).contains("\"choices\":[]");
        assertThat(summary).contains("\"usage\":{\"prompt_tokens\":1000000,\"completion_tokens\":1000000,\"total_tokens\":2000000}");
        assertThat(summary).doesNotContain("session_cost_usd");
    }

    @Test
    void aStreamThatFailsMidWayCarriesNoCostSummary() {
        var chunks = Flux.just(new ProviderResponse.StreamChunk("s", 0, "hi", false, List.of(), null))
                .concatWith(Flux.error(new com.aether.gateway.core.domain.ProviderStreamException(503, "provider_error", "down", true)));
        when(chatStreamUseCase.stream(any())).thenReturn(JdkFlowAdapter.publisherToFlowPublisher(chunks));

        String body = streamedBody(send(client(), request(List.of(new ChatMessageDto("user", "hi")), true), Map.of("X-Aether-Session-Id", "run-1")));

        assertThat(body).doesNotContain("\"aether\"");
    }

    @Test
    void aRunReportsItsRemainingBudgetAndSteps() {
        Map<String, String> run = Map.of(
                "X-Aether-Session-Id", "run-1", "X-Aether-Run-Budget-USD", "2.00", "X-Aether-Run-Max-Steps", "5");

        send(client(), userTurn(), run)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Run-Budget-Remaining-USD", "1.40")
                .expectHeader().valueEquals("X-Aether-Run-Steps-Remaining", "4");
    }

    @Test
    void aRunThatHasSpentItsBudgetIsStoppedOnTheNextTurnBeforeTheProviderCall() {
        WebTestClient client = client();
        send(client, userTurn(), Map.of("X-Aether-Session-Id", "run-1", "X-Aether-Run-Budget-USD", "0.50")).expectStatus().isOk();

        send(client, userTurn(), Map.of("X-Aether-Session-Id", "run-1"))
                .expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.title").isEqualTo("run_budget_exceeded");

        verify(chatCompletionUseCase, times(1)).complete(any());
    }

    @Test
    void aRunAtItsStepCeilingIsRefusedAndAHigherCeilingLaterIsIgnored() {
        WebTestClient client = client();
        send(client, userTurn(), Map.of("X-Aether-Session-Id", "run-1", "X-Aether-Run-Max-Steps", "1")).expectStatus().isOk();

        send(client, userTurn(), Map.of("X-Aether-Session-Id", "run-1", "X-Aether-Run-Max-Steps", "10"))
                .expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.title").isEqualTo("run_step_limit");
    }

    @Test
    void runHeadersWithoutASessionAreABadRequest() {
        send(client(), userTurn(), Map.of("X-Aether-Run-Max-Steps", "3"))
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.title").isEqualTo("invalid_run_limits");

        verify(chatCompletionUseCase, never()).complete(any());
    }

    @Test
    void aMalformedRunBudgetIsABadRequest() {
        send(client(), userTurn(), Map.of("X-Aether-Session-Id", "run-1", "X-Aether-Run-Budget-USD", "lots"))
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.title").isEqualTo("invalid_run_limits");
    }

    @Test
    void aSessionWithoutRunHeadersCarriesNoRunHeaders() {
        send(client(), userTurn(), Map.of("X-Aether-Session-Id", "run-1"))
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-Run-Budget-Remaining-USD")
                .expectHeader().doesNotExist("X-Aether-Run-Steps-Remaining");
    }
}
