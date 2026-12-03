package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.AttemptOutcome;
import com.aether.gateway.core.domain.CacheDecision;
import com.aether.gateway.core.domain.ProviderAttempt;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.PromptVersion;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.RequestMetrics;
import java.math.BigDecimal;
import com.aether.gateway.core.domain.RouteCacheConfig;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.TokenEstimator;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.ToolsNotSupportedException;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ApiKeyLookupPort;
import com.aether.gateway.core.port.CachePort;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.core.port.CostModelPort;
import com.aether.gateway.core.port.IpRateLimitPort;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.domain.GenAiOperation;
import com.aether.gateway.core.port.GenAiTelemetryPort;
import java.util.concurrent.CopyOnWriteArrayList;
import com.aether.gateway.core.port.PromptRegistryPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.core.port.RequestLogPort;
import com.aether.gateway.router.routing.RoutingSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatCompletionControllerGenAiTelemetryTest {

    private final ChatCompletionUseCase chatCompletionUseCase = mock(ChatCompletionUseCase.class, CALLS_REAL_METHODS);
    private final ChatStreamUseCase chatStreamUseCase = mock(ChatStreamUseCase.class, CALLS_REAL_METHODS);
    private final List<String> attemptEvents = new CopyOnWriteArrayList<>();
    private final IpRateLimitPort ipRateLimitPort = mock(IpRateLimitPort.class);
    private final CachePort cachePort = mock(CachePort.class);
    private final RoutingSource routingSource = mock(RoutingSource.class);
    private final CostModelPort costModelPort = mock(CostModelPort.class);
    private final List<GenAiOperation> recorded = new CopyOnWriteArrayList<>();

    private WebTestClient client() {
        when(ipRateLimitPort.tryConsume(anyString())).thenReturn(true);
        when(routingSource.routeFor("claude")).thenReturn(Optional.of(new RouteConfig(
                "claude", List.of(new ChainMember("anthropic-main", "claude-haiku-5-5", 100)),
                new RouteCacheConfig(true, OptionalDouble.empty(), Duration.ofMinutes(5), false))));
        when(cachePort.lookup(anyString(), any(), any(), anyBoolean())).thenReturn(new CacheDecision.Miss());
        when(costModelPort.pricingFor(anyString(), anyString())).thenReturn(Optional.empty());
        when(costModelPort.pricingFor("anthropic-main", "claude-haiku-5-5")).thenReturn(Optional.of(new ModelPricing(
                "anthropic-main", "claude-haiku-5-5", new BigDecimal("0.10"), new BigDecimal("0.50"))));
        GenAiTelemetryPort telemetry = new GenAiTelemetryPort() {
            @Override
            public void record(GenAiOperation operation) {
                recorded.add(operation);
            }

            @Override
            public GenAiSpan start(String operationName, String requestModel) {
                attemptEvents.add("request " + operationName + " " + requestModel);
                return new GenAiSpan() {
                    @Override
                    public void end(GenAiOperation operation) {
                        recorded.add(operation);
                    }

                    @Override
                    public InFlightAttempt started(ProviderAttempt attempt) {
                        attemptEvents.add("start " + attempt.provider());
                        return outcome -> attemptEvents.add("end " + attempt.provider() + " " + outcome.outcome());
                    }
                };
            }
        };
        var controller = new ChatCompletionController(
                chatCompletionUseCase, chatStreamUseCase, mock(ApiKeyLookupPort.class), mock(QuotaPort.class),
                ipRateLimitPort, mock(TokenEstimator.class), cachePort, routingSource, mock(MetricsPort.class),
                mock(RequestLogPort.class), costModelPort, mock(PromptRegistryPort.class), keyId -> com.aether.gateway.core.domain.pii.PiiPolicy.OFF,  new ChatCompletionDtoMapper(),
                Schedulers.immediate(), true, 0.94, TestSessionGates.unguarded(), telemetry);
        return WebTestClient.bindToController(controller).build();
    }

    private static ChatCompletionResponse response() {
        return new ChatCompletionResponse("msg_1", "chat.completion", 1L, "claude-haiku-5-5-20261001",
                List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", "hi back"), "length")),
                Usage.of(1_000_000, 1_000_000));
    }

    private void post() {
        post(false);
    }

    private void post(boolean stream) {
        client().post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ChatCompletionRequestDto("claude", List.of(new ChatMessageDto("user", "hello")), stream, 0.3, null, null,
                        null, null, null, 256, null, null, null, null, null))
                .exchange()
                .expectBody(String.class)
                .returnResult();
    }

    @Test
    void providerAttemptsAreReportedInsideTheLiveRequestSpan() {
        when(chatCompletionUseCase.complete(any(), any())).thenAnswer(invocation -> {
            ProviderAttemptObserver attempts = invocation.getArgument(1);
            attempts.started(new ProviderAttempt("openai-main", "gpt-4o", 1)).ended(AttemptOutcome.failedOver("rate_limited"));
            attempts.started(new ProviderAttempt("anthropic-main", "claude-haiku-5-5", 2)).ended(AttemptOutcome.served());
            return new ProviderResponse.Completion(response(), "anthropic-main", 2, List.of("openai-main", "anthropic-main"));
        });

        post();

        assertThat(attemptEvents).containsExactly(
                "request chat claude", "start openai-main", "end openai-main failed_over", "start anthropic-main", "end anthropic-main served");
        assertThat(recorded).singleElement().satisfies(op -> assertThat(op.status()).isEqualTo("OK"));
    }

    @Test
    void streamedAttemptsAreReportedInsideTheLiveRequestSpanAndTheFinalChunkSuppliesTheFinishReason() {
        when(chatStreamUseCase.stream(any(), any())).thenAnswer(invocation -> {
            ProviderAttemptObserver attempts = invocation.getArgument(1);
            var attempt = attempts.started(new ProviderAttempt("anthropic-main", "claude-haiku-5-5", 1));
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.just(
                            new ProviderResponse.StreamChunk("s", 0, "hi", false),
                            new ProviderResponse.StreamChunk("s", 0, "", true, List.of(), "length", Usage.of(3, 2)))
                    .doOnComplete(() -> attempt.ended(AttemptOutcome.served())));
        });

        post(true);

        assertThat(attemptEvents).containsExactly("request chat claude", "start anthropic-main", "end anthropic-main served");
        assertThat(recorded).singleElement().satisfies(op -> {
            assertThat(op.status()).isEqualTo("OK");
            assertThat(op.finishReasons()).containsExactly("length");
        });
    }

    @Test
    void recordsOneGenAiChatOperationDescribingTheServedCompletion() {
        when(chatCompletionUseCase.complete(any())).thenReturn(
                new ProviderResponse.Completion(response(), "anthropic-main", 2, List.of("openai-main", "anthropic-main")));

        post();

        assertThat(recorded).singleElement().satisfies(op -> {
            assertThat(op.operationName()).isEqualTo("chat");
            assertThat(op.providerName()).isEqualTo("anthropic-main");
            assertThat(op.requestModel()).isEqualTo("claude");
            assertThat(op.responseModel()).isEqualTo("claude-haiku-5-5-20261001");
            assertThat(op.inputTokens()).isEqualTo(1_000_000);
            assertThat(op.outputTokens()).isEqualTo(1_000_000);
            assertThat(op.finishReasons()).containsExactly("length");
            assertThat(op.temperature()).isEqualTo(0.3);
            assertThat(op.maxTokens()).isEqualTo(256);
            assertThat(op.costUsd()).isEqualByComparingTo("0.60");
            assertThat(op.cacheStatus()).isEqualTo("MISS");
            assertThat(op.attemptCount()).isEqualTo(2);
            assertThat(op.failoverChain()).containsExactly("openai-main", "anthropic-main");
            assertThat(op.status()).isEqualTo("OK");
            assertThat(op.inputContent()).contains("hello");
            assertThat(op.outputContent()).isEqualTo("hi back");
        });
    }

    @Test
    void recordsAFailedOperationWhenEveryProviderFails() {
        when(chatCompletionUseCase.complete(any())).thenReturn(
                new ProviderResponse.ProviderError("upstream_error", "boom", 502, true, 1, List.of("anthropic-main")));

        post();

        assertThat(recorded).singleElement().satisfies(op -> {
            assertThat(op.status()).isEqualTo("FAILED");
            assertThat(op.finishReasons()).isEmpty();
            assertThat(op.responseModel()).isNull();
        });
    }
}
