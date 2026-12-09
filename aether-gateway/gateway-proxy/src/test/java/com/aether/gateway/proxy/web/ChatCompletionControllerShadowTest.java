package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.experiment.AbArm;
import com.aether.gateway.core.domain.experiment.AbAssigner;
import com.aether.gateway.core.domain.experiment.AbPolicy;
import com.aether.gateway.core.domain.experiment.AbStickiness;
import com.aether.gateway.core.domain.experiment.ShadowPolicy;
import com.aether.gateway.core.domain.experiment.ShadowRecord;
import com.aether.gateway.core.domain.PromptVersion;
import com.aether.gateway.observability.inmemory.InMemoryShadowRecordStore;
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
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerShadowTest {

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, org.mockito.Mockito.CALLS_REAL_METHODS);
    private final IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final MetricsPort metricsPort = mock(MetricsPort.class);
    private final RequestLogPort requestLogPort = mock(RequestLogPort.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);

    private static AbPolicy split(int controlWeight, int candidateWeight) {
        return new AbPolicy(List.of(
                new AbArm("control", "chat-v1", controlWeight),
                new AbArm("candidate", "chat-v2", candidateWeight)), AbStickiness.SESSION);
    }

    private final InMemoryShadowRecordStore shadows = new InMemoryShadowRecordStore(100);
    private final PromptRegistryPort prompts = mock(PromptRegistryPort.class);

    private WebTestClient client(AbPolicy policy) {
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor(anyString())).thenReturn(Optional.empty());
        when(routingSource.routeFor("chat-ab")).thenReturn(Optional.of(RouteConfig.ab("chat-ab", policy)));
        when(routingSource.routeFor("chat-v1")).thenReturn(Optional.of(
                new RouteConfig("chat-v1", List.of(new ChainMember("incumbent", "model-v1", null)))));
        when(routingSource.routeFor("chat-v2")).thenReturn(Optional.of(
                new RouteConfig("chat-v2", List.of(new ChainMember("challenger", "model-v2", null)))));
        when(routingSource.routeFor("plain")).thenReturn(Optional.of(
                new RouteConfig("plain", List.of(new ChainMember("incumbent", "model-v1", null)))
                        .withShadow(Optional.of(new ShadowPolicy("chat-v2", 100, new BigDecimal("1.00"), Optional.empty())))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(chatCompletionUseCase.complete(any())).thenAnswer(invocation -> {
            ChatCompletionRequest request = invocation.getArgument(0);
            String provider = request.model().equals("chat-v2") ? "challenger" : "incumbent";
            return new ProviderResponse.Completion(response(request.model()), provider, 1, List.of(provider));
        });
        var controller = new ChatCompletionController(
                chatCompletionUseCase,
                mock(ChatStreamUseCase.class),
                mock(ApiKeyLookupPort.class),
                mock(QuotaPort.class),
                ipRateLimitPort,
                mock(TokenEstimator.class),
                cachePort,
                routingSource,
                metricsPort,
                requestLogPort,
                costModelPort,
                prompts,
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,
                new ChatCompletionDtoMapper(),
                Schedulers.immediate(),
                true,
                0.94,
                TestSessionGates.unguarded());
        controller.setShadowMirroring(shadows, Runnable::run, Clock.systemUTC());
        return WebTestClient.bindToController(controller).build();
    }

    private static ChatCompletionResponse response(String model) {
        return new ChatCompletionResponse("r1", "chat.completion", 1L, model,
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "Paris"), "stop")), Usage.of(5, 1));
    }

    private static ChatCompletionRequestDto ask(String model) {
        return new ChatCompletionRequestDto(model, List.of(new ChatMessageDto("user", "hi")), false, null, null, null);
    }

    private WebTestClient.ResponseSpec post(WebTestClient client, String model, String sessionId) {
        var request = client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON);
        if (sessionId != null) {
            request = request.header("X-Aether-Session-Id", sessionId);
        }
        return request.bodyValue(ask(model)).exchange();
    }

    private List<String> calledRoutes() {
        var routed = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase, org.mockito.Mockito.atLeastOnce()).complete(routed.capture());
        return routed.getAllValues().stream().map(ChatCompletionRequest::model).toList();
    }

    @Test
    void aShadowedRouteAnswersFromItsOwnChainAndMirrorsTheRequestToTheCandidate() {
        post(client(split(50, 50)), "plain", null)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-Provider", "incumbent")
                .expectBody().jsonPath("$.model").isEqualTo("plain");

        assertThat(calledRoutes()).containsExactly("plain", "chat-v2");
        assertThat(shadows.recent("plain", 10)).singleElement().satisfies(record -> {
            assertThat(record.candidateRoute()).isEqualTo("chat-v2");
            assertThat(record.status()).isEqualTo("OK");
            assertThat(record.output()).isEqualTo("Paris");
            assertThat(record.primaryOutput()).isEqualTo("Paris");
        });
        verify(metricsPort).recordShadow("plain", "ok");
    }

    @Test
    void theShadowCallIsNotInTheRequestLogSoItNeverCountsAgainstTheCallersSpend() {
        post(client(split(50, 50)), "plain", null).expectStatus().isOk();

        verify(requestLogPort, org.mockito.Mockito.times(1)).log(any(RequestLogEntry.class));
    }

    @Test
    void aRouteWithoutAShadowIsNeverMirrored() {
        post(client(split(100, 0)), "chat-ab", null).expectStatus().isOk();

        assertThat(calledRoutes()).containsExactly("chat-v1");
        assertThat(shadows.shadowStats()).isEmpty();
    }

    @Test
    void aPromptArmRendersItsOwnVersionOfTheClientsPrompt() {
        AbPolicy promptSplit = new AbPolicy(List.of(
                new AbArm("control", "chat-v1", 0),
                new AbArm("candidate", "chat-v1", 100, "2")), AbStickiness.KEY);
        WebTestClient client = client(promptSplit);
        when(prompts.findByNameAndVersion("greet", 2)).thenReturn(Optional.of(new PromptVersion(
                "p-1", "greet", 2, List.of(new ChatMessage("user", "Hello v2")), java.util.Set.of(), null, java.time.Instant.now())));

        client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .header("X-Aether-Prompt", "greet@production")
                .bodyValue(new ChatCompletionRequestDto("chat-ab", null, false, null, null, null))
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-AB-Arm", "candidate")
                .expectHeader().valueEquals("X-Aether-Prompt-Version", "2");

        var routed = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase).complete(routed.capture());
        assertThat(routed.getValue().messages()).extracting(ChatMessage::content).containsExactly("Hello v2");
    }
}
