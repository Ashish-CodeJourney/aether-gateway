package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.Embedding;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.audit.RequestContent;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.EmbeddingUseCase;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EmbeddingsControllerAuditExportTest {

    private record Exported(RequestLogEntry entry, RequestContent content) {
    }

    @Test
    void exportsEmbeddingRequestMetadataWithoutBodies() {
        EmbeddingUseCase embeddingUseCase = mock(EmbeddingUseCase.class);
        IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
        CostModelPort costModelPort = mock(CostModelPort.class, org.mockito.Mockito.CALLS_REAL_METHODS);
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(embeddingUseCase.embed(any())).thenReturn(new EmbeddingOutcome.Success(
                new EmbeddingResponse("upstream-embed", List.of(new Embedding(0, List.of(0.25f))), 3),
                "primary", "upstream-embed", 1, List.of("primary")));
        List<Exported> exported = new CopyOnWriteArrayList<>();
        var controller = new EmbeddingsController(
                embeddingUseCase,
                new RequestAdmission(mock(ApiKeyLookupPort.class), mock(QuotaPort.class), ipRateLimitPort, true),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,
                mock(MetricsPort.class), mock(RequestLogPort.class), costModelPort, Schedulers.immediate(),
                GenAiTelemetryPort.NOOP, (entry, content) -> exported.add(new Exported(entry, content)));

        WebTestClient.bindToController(controller).build().post().uri("/v1/embeddings")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\": \"embed\", \"input\": \"hello world\"}")
                .exchange()
                .expectStatus().isOk();

        assertThat(exported).singleElement().satisfies(export -> {
            assertThat(export.entry().routeAlias()).isEqualTo("embed");
            assertThat(export.entry().provider()).isEqualTo("primary");
            assertThat(export.entry().inputTokens()).isEqualTo(3);
            assertThat(export.content()).isEqualTo(RequestContent.NONE);
        });
    }
}
