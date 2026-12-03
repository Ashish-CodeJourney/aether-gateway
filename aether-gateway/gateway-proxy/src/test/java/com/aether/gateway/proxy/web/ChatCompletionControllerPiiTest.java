package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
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
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerPiiTest {

    private static final String KEY_ID = "3f0e6c1e-8a43-4c55-9d0e-0b6f1a2b3c4d";
    private static final String USER_TEXT = "Email jane@corp.io about card 4111 1111 1111 1111";

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ChatStreamUseCase chatStreamUseCase = mock(ChatStreamUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final TokenEstimator tokenEstimator = mock(TokenEstimator.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);

    private WebTestClient client(PiiPolicy policy, CacheDecision cacheDecision) {
        var key = new ApiKeyContext(KEY_ID, 10, 5, 10_000_000L);
        when(apiKeyLookupPort.findByRawKey("aeth_real")).thenReturn(Optional.of(key));
        when(tokenEstimator.estimatePessimisticTotal(any())).thenReturn(50L);
        when(quotaPort.checkAndReserve(eq(key), anyString(), anyLong())).thenReturn(new QuotaDecision.Allowed("req-1", 9_000_000, false));
        when(routingSource.routeFor("mock")).thenReturn(Optional.of(new RouteConfig(
                "mock", List.of(), new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofMinutes(5), false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(cacheDecision);
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        var controller = new ChatCompletionController(
                chatCompletionUseCase, chatStreamUseCase, apiKeyLookupPort, quotaPort, mock(IpRateLimitPort.class), tokenEstimator,
                cachePort, routingSource, metricsPort, requestLogPort, costModelPort, mock(PromptRegistryPort.class),
                keyId -> KEY_ID.equals(keyId) ? policy : PiiPolicy.OFF,
                new ChatCompletionDtoMapper(), Schedulers.immediate(), false, 0.94, TestSessionGates.unguarded());
        return WebTestClient.bindToController(controller).build();
    }

    private static ProviderResponse.Completion reply(String content) {
        return new ProviderResponse.Completion(new ChatCompletionResponse("r1", "chat.completion", 1, "mock",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", content), "stop")), Usage.of(5, 5)));
    }

    private WebTestClient.ResponseSpec send(WebTestClient client, boolean stream) {
        return client.post().uri("/v1/chat/completions")
                .header("Authorization", "Bearer aeth_real")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ChatCompletionRequestDto("mock", List.of(new ChatMessageDto("user", USER_TEXT)), stream, null, null, null))
                .exchange();
    }

    private ChatCompletionRequest requestSentToTheProvider() {
        var captor = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase).complete(captor.capture());
        return captor.getValue();
    }

    @Test
    void redactSendsPlaceholdersUpstreamAndRestoresThemForTheClient() {
        when(chatCompletionUseCase.complete(any())).thenReturn(reply("Sure, I will email [EMAIL_1] about [CREDIT_CARD_1]."));

        send(client(PiiPolicy.of(PiiMode.REDACT), new CacheDecision.Miss()), false)
                .expectStatus().isOk()
                .expectBody().jsonPath("$.choices[0].message.content")
                .isEqualTo("Sure, I will email jane@corp.io about 4111 1111 1111 1111.");

        assertThat(requestSentToTheProvider().messages().getFirst().content())
                .isEqualTo("Email [EMAIL_1] about card [CREDIT_CARD_1]");
    }

    @Test
    void theCacheSeesOnlyTheRedactedRequestAndStoresThePlaceholderFormOfTheResponse() {
        when(chatCompletionUseCase.complete(any())).thenReturn(reply("Mailing [EMAIL_1]"));

        send(client(PiiPolicy.of(PiiMode.REDACT), new CacheDecision.Miss()), false).expectStatus().isOk();

        var looked = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(cachePort).lookup(eq(KEY_ID), looked.capture(), any(), anyBoolean());
        assertThat(looked.getValue().messages().getFirst().content()).doesNotContain("jane@corp.io");
        var stored = ArgumentCaptor.forClass(String.class);
        var storedRequest = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(cachePort).store(eq(KEY_ID), storedRequest.capture(), stored.capture(), any(), any());
        assertThat(stored.getValue()).contains("Mailing [EMAIL_1]").doesNotContain("jane@corp.io");
        assertThat(storedRequest.getValue().messages().getFirst().content()).doesNotContain("jane@corp.io");
    }

    @Test
    void aCacheHitIsRestoredWithTheCurrentRequestsOwnValues() {
        String cached = new ChatCompletionDtoMapper().toJson(new ChatCompletionResponseDto("c1", "chat.completion", 1, "mock",
                List.of(new ChoiceDto(0, new ChatMessageDto("assistant", "Mailing [EMAIL_1]"), "stop")), new UsageDto(1, 1, 2)));

        send(client(PiiPolicy.of(PiiMode.REDACT), new CacheDecision.ExactHit("entry-1", cached)), false)
                .expectStatus().isOk()
                .expectBody().jsonPath("$.choices[0].message.content").isEqualTo("Mailing jane@corp.io");
    }

    @Test
    void maskSendsPlaceholdersAndNeverRestoresThem() {
        when(chatCompletionUseCase.complete(any())).thenReturn(reply("Mailing [EMAIL_1]"));

        send(client(PiiPolicy.of(PiiMode.MASK), new CacheDecision.Miss()), false)
                .expectStatus().isOk()
                .expectBody().jsonPath("$.choices[0].message.content").isEqualTo("Mailing [EMAIL_1]");

        assertThat(requestSentToTheProvider().messages().getFirst().content()).doesNotContain("jane@corp.io");
    }

    @Test
    void blockRejectsTheRequestWithoutCallingTheProviderAndReleasesTheReservation() {
        send(client(PiiPolicy.of(PiiMode.BLOCK), new CacheDecision.Miss()), false)
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.title").isEqualTo("pii_detected")
                .jsonPath("$.detail").value(detail -> assertThat((String) detail)
                        .contains("CREDIT_CARD").contains("EMAIL").doesNotContain("jane@corp.io"));

        verify(chatCompletionUseCase, never()).complete(any());
        verify(cachePort, never()).lookup(anyString(), any(), any(), anyBoolean());
        verify(quotaPort).reconcile(KEY_ID, "req-1", 0);
        verify(quotaPort).releaseConcurrencySlot(KEY_ID, "req-1");
        var entry = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort, timeout(1000)).log(entry.capture());
        assertThat(entry.getValue().status()).isEqualTo("PII_BLOCKED");
        assertThat(entry.getValue().errorCode()).isEqualTo("pii_detected");
    }

    @Test
    void recordsDetectionCountsPerCategoryForTheConfiguredAction() {
        when(chatCompletionUseCase.complete(any())).thenReturn(reply("ok"));

        send(client(PiiPolicy.of(PiiMode.REDACT), new CacheDecision.Miss()), false).expectStatus().isOk();

        verify(metricsPort).recordPiiDetections(Map.of(PiiCategory.EMAIL, 1L, PiiCategory.CREDIT_CARD, 1L), PiiMode.REDACT);
    }

    @Test
    void offLeavesTheRequestExactlyAsTheClientSentIt() {
        when(chatCompletionUseCase.complete(any())).thenReturn(reply("ok"));

        send(client(PiiPolicy.OFF, new CacheDecision.Miss()), false).expectStatus().isOk();

        assertThat(requestSentToTheProvider().messages().getFirst().content()).isEqualTo(USER_TEXT);
        verify(metricsPort, never()).recordPiiDetections(any(), any());
    }

    @Test
    void restoresAPlaceholderSplitAcrossStreamedChunks() {
        when(chatStreamUseCase.stream(any())).thenReturn(JdkFlowAdapter.publisherToFlowPublisher(Flux.just(
                new ProviderResponse.StreamChunk("s", 0, "Mailing [EMA", false),
                new ProviderResponse.StreamChunk("s", 1, "IL_1] now", false),
                new ProviderResponse.StreamChunk("s", 2, "", true))));

        List<String> events = send(client(PiiPolicy.of(PiiMode.REDACT), new CacheDecision.Miss()), true)
                .expectStatus().isOk()
                .returnResult(String.class).getResponseBody().collectList().block(Duration.ofSeconds(5));

        String joined = String.join("", events);
        assertThat(joined).contains("jane@corp.io now").doesNotContain("[EMA").doesNotContain("EMAIL_1");
        var stored = ArgumentCaptor.forClass(String.class);
        verify(cachePort, timeout(1000)).store(eq(KEY_ID), any(), stored.capture(), any(), any());
        assertThat(stored.getValue()).contains("Mailing [EMAIL_1] now").doesNotContain("jane@corp.io");
    }

    @Test
    void aStreamedCacheHitIsReplayedWithRestoredValues() {
        String cached = new ChatCompletionDtoMapper().toJson(new ChatCompletionResponseDto("c1", "chat.completion", 1, "mock",
                List.of(new ChoiceDto(0, new ChatMessageDto("assistant", "Mailing [EMAIL_1]"), "stop")), new UsageDto(1, 1, 2)));

        List<String> events = send(client(PiiPolicy.of(PiiMode.REDACT), new CacheDecision.ExactHit("entry-1", cached)), true)
                .expectStatus().isOk()
                .returnResult(String.class).getResponseBody().collectList().block(Duration.ofSeconds(5));

        assertThat(String.join("", events)).contains("jane@corp.io").doesNotContain("EMAIL_1");
    }
}
