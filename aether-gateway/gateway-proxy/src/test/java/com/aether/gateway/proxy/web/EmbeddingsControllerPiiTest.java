package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.pii.PiiCategory;
import com.aether.gateway.core.domain.pii.PiiMode;
import com.aether.gateway.core.domain.pii.PiiPolicy;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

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

class EmbeddingsControllerPiiTest {

    private static final String KEY_ID = "3f0e6c1e-8a43-4c55-9d0e-0b6f1a2b3c4d";

    private final EmbeddingUseCase embeddingUseCase = mock(EmbeddingUseCase.class);
    private final ApiKeyLookupPort apiKeyLookupPort = mock(ApiKeyLookupPort.class);
    private final QuotaPort quotaPort = mock(QuotaPort.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class, org.mockito.Mockito.CALLS_REAL_METHODS);

    private WebTestClient client(PiiPolicy policy) {
        var key = new ApiKeyContext(KEY_ID, 10, 5, 10_000_000L);
        when(apiKeyLookupPort.findByRawKey("aeth_real")).thenReturn(Optional.of(key));
        when(quotaPort.checkAndReserve(eq(key), anyString(), anyLong())).thenReturn(new QuotaDecision.Allowed("req-1", 9_000_000, false));
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(embeddingUseCase.embed(any())).thenReturn(new EmbeddingOutcome.Success(
                new EmbeddingResponse("e", List.of(new Embedding(0, List.of(0.5f))), 3), "p", "e", 1, List.of()));
        var controller = new EmbeddingsController(
                embeddingUseCase,
                new RequestAdmission(apiKeyLookupPort, quotaPort, mock(IpRateLimitPort.class), false),
                keyId -> policy,
                metricsPort, requestLogPort, costModelPort, Schedulers.immediate(),
                com.aether.gateway.core.port.GenAiTelemetryPort.NOOP);
        return WebTestClient.bindToController(controller).build();
    }

    private static WebTestClient.ResponseSpec post(WebTestClient client) {
        return client.post().uri("/v1/embeddings")
                .header("Authorization", "Bearer aeth_real")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\": \"embed\", \"input\": [\"profile of jane@corp.io\", \"plain\"]}")
                .exchange();
    }

    @Test
    void redactedInputsAreWhatTheProviderEmbeds() {
        post(client(PiiPolicy.of(PiiMode.REDACT))).expectStatus().isOk();

        var captor = ArgumentCaptor.forClass(EmbeddingRequest.class);
        verify(embeddingUseCase).embed(captor.capture());
        assertThat(captor.getValue().inputs()).containsExactly("profile of [EMAIL_1]", "plain");
        verify(metricsPort).recordPiiDetections(Map.of(PiiCategory.EMAIL, 1L), PiiMode.REDACT);
    }

    @Test
    void blockRejectsTheRequestAndReleasesTheReservation() {
        post(client(PiiPolicy.of(PiiMode.BLOCK)))
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("pii_detected")
                .jsonPath("$.error.message").value(message -> assertThat((String) message).contains("EMAIL").doesNotContain("jane@corp.io"));

        verify(embeddingUseCase, never()).embed(any());
        verify(quotaPort).reconcile(KEY_ID, "req-1", 0);
        var entry = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort).log(entry.capture());
        assertThat(entry.getValue().status()).isEqualTo("PII_BLOCKED");
    }

    @Test
    void offEmbedsTheInputsVerbatim() {
        post(client(PiiPolicy.OFF)).expectStatus().isOk();

        var captor = ArgumentCaptor.forClass(EmbeddingRequest.class);
        verify(embeddingUseCase).embed(captor.capture());
        assertThat(captor.getValue().inputs()).containsExactly("profile of jane@corp.io", "plain");
    }

    @Test
    void theCallingKeyIdReachesTheProviderSoABringYourOwnKeyMappingCanApply() {
        List.of(PiiPolicy.OFF, PiiPolicy.of(PiiMode.REDACT)).forEach(policy -> {
            org.mockito.Mockito.clearInvocations(embeddingUseCase);
            post(client(policy)).expectStatus().isOk();

            var captor = ArgumentCaptor.forClass(EmbeddingRequest.class);
            verify(embeddingUseCase).embed(captor.capture());
            assertThat(captor.getValue().apiKeyId()).isEqualTo(KEY_ID);
        });
    }
}
