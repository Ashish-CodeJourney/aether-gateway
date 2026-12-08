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

class ChatCompletionControllerAbSplitTest {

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

    private WebTestClient client(AbPolicy policy) {
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor(anyString())).thenReturn(Optional.empty());
        when(routingSource.routeFor("chat-ab")).thenReturn(Optional.of(RouteConfig.ab("chat-ab", policy)));
        when(routingSource.routeFor("chat-v1")).thenReturn(Optional.of(
                new RouteConfig("chat-v1", List.of(new ChainMember("incumbent", "model-v1", null)))));
        when(routingSource.routeFor("chat-v2")).thenReturn(Optional.of(
                new RouteConfig("chat-v2", List.of(new ChainMember("challenger", "model-v2", null)))));
        when(routingSource.routeFor("plain")).thenReturn(Optional.of(
                new RouteConfig("plain", List.of(new ChainMember("incumbent", "model-v1", null)))));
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
                mock(PromptRegistryPort.class),
                keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,
                new ChatCompletionDtoMapper(),
                Schedulers.immediate(),
                true,
                0.94,
                TestSessionGates.unguarded());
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

    private String routedModel() {
        var routed = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(chatCompletionUseCase).complete(routed.capture());
        return routed.getValue().model();
    }

    private RequestLogEntry loggedEntry() {
        var logged = ArgumentCaptor.forClass(RequestLogEntry.class);
        verify(requestLogPort).log(logged.capture());
        return logged.getValue();
    }

    @Test
    void anAbRouteServesTheAssignedArmAndReportsIt() {
        post(client(split(0, 100)), "chat-ab", null)
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Aether-AB-Arm", "candidate")
                .expectHeader().valueEquals("X-Aether-Provider", "challenger");

        assertThat(routedModel()).isEqualTo("chat-v2");
        verify(metricsPort).recordAbAssignment("chat-ab", "candidate");
    }

    @Test
    void theRequestLogKeepsTheAbAliasAndTheArm() {
        post(client(split(100, 0)), "chat-ab", null).expectStatus().isOk();

        RequestLogEntry entry = loggedEntry();
        assertThat(entry.routeAlias()).isEqualTo("chat-ab");
        assertThat(entry.provider()).isEqualTo("incumbent");
        assertThat(entry.abArm()).isEqualTo("control");
    }

    @Test
    void eachSessionGetsTheArmItsStickyValueHashesTo() {
        AbPolicy policy = split(50, 50);
        WebTestClient client = client(policy);

        IntStream.range(0, 10).mapToObj(i -> "session-" + i).forEach(session -> {
            String expected = AbAssigner.assign(policy, "chat-ab", "session:" + session).name();
            post(client, "chat-ab", session).expectHeader().valueEquals("X-Aether-AB-Arm", expected);
            post(client, "chat-ab", session).expectHeader().valueEquals("X-Aether-AB-Arm", expected);
        });
    }

    @Test
    void aRouteWithoutASplitHasNoArm() {
        post(client(split(50, 50)), "plain", null)
                .expectStatus().isOk()
                .expectHeader().doesNotExist("X-Aether-AB-Arm");

        assertThat(routedModel()).isEqualTo("plain");
        assertThat(loggedEntry().abArm()).isNull();
        verify(metricsPort, never()).recordAbAssignment(any(), any());
    }
}
