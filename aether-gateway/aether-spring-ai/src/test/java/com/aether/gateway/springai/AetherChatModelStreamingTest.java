package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.ProviderInteraction;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.ai.tool.annotation.Tool;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;

import java.lang.reflect.RecordComponent;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.aether.gateway.springai.Gateways.ROUTE;
import static com.aether.gateway.springai.Gateways.chatModelOn;
import static com.aether.gateway.testkit.RequestMatchers.request;
import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class AetherChatModelStreamingTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final ChatCompletionUseCase NO_BLOCKING_CALLS = request -> {
        throw new AssertionError("a streamed call must not use the blocking use case");
    };

    static final class OrderTools {

        private final List<Integer> lookedUp = new CopyOnWriteArrayList<>();

        @Tool(name = "lookup_order", description = "Looks up the status of an order")
        String lookupOrder(int orderId) {
            lookedUp.add(orderId);
            return "shipped";
        }
    }

    private static AetherChatModel modelStreaming(ChatStreamUseCase stream) {
        return AetherChatModel.builder().chat(NO_BLOCKING_CALLS).stream(stream)
                .defaultOptions(AetherChatOptions.builder().model(ROUTE).build()).build();
    }

    private static AetherChatModel modelStreaming(Flux<StreamChunk> upstream) {
        return modelStreaming(request -> JdkFlowAdapter.publisherToFlowPublisher(upstream));
    }

    private static StreamChunk text(String delta) {
        return new StreamChunk("chatcmpl-1", 0, delta, false);
    }

    private static StreamChunk lastText(String delta) {
        return new StreamChunk("chatcmpl-1", 0, delta, true, List.of(), "stop", Usage.of(9, 3));
    }

    private static StreamChunk toolFragment(int index, String id, String name, String argumentsFragment) {
        return new StreamChunk("chatcmpl-1", 0, "", false, List.of(new ToolCallDelta(index, id, name, argumentsFragment)), null);
    }

    private static String textOf(ChatResponse response) {
        return response.getResult().getOutput().getText();
    }

    @Test
    void streamsTheReplyOneChunkPerProviderChunk() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("one two three four").streamedAs(Streaming.byWord()));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        List<String> chunks = model.stream(new Prompt("count")).map(AetherChatModelStreamingTest::textOf).collectList().block(TIMEOUT);

        assertThat(chunks).containsExactly("one ", "two ", "three ", "four");
        assertThat(primary.lastRequest().stream()).isTrue();
        assertThat(primary.lastRequest().model()).isEqualTo(ROUTE);
    }

    @Test
    void emitsEachChunkBeforeTheProviderSendsTheNext() {
        Sinks.Many<StreamChunk> provider = Sinks.many().unicast().onBackpressureBuffer();
        AetherChatModel model = modelStreaming(provider.asFlux());

        StepVerifier.create(model.stream(new Prompt("hello")).map(AetherChatModelStreamingTest::textOf))
                .then(() -> provider.tryEmitNext(text("Hel")))
                .expectNext("Hel")
                .then(() -> provider.tryEmitNext(lastText("lo")))
                .expectNext("lo")
                .then(provider::tryEmitComplete)
                .expectComplete()
                .verify(TIMEOUT);
    }

    @Test
    void asksTheProviderOnlyForWhatTheSubscriberAskedFor() {
        AtomicLong requested = new AtomicLong();
        Flux<StreamChunk> provider = Flux.just(text("a"), text("b"), lastText("c")).doOnRequest(requested::addAndGet);
        AetherChatModel model = modelStreaming(provider);

        StepVerifier.create(model.stream(new Prompt("hello")).map(AetherChatModelStreamingTest::textOf), 1)
                .expectNext("a")
                .then(() -> assertThat(requested).hasValue(1))
                .thenRequest(2)
                .expectNext("b", "c")
                .expectComplete()
                .verify(TIMEOUT);
    }

    @Test
    void cancellingTheStreamCancelsTheProviderCall() {
        AtomicBoolean cancelled = new AtomicBoolean();
        Sinks.Many<StreamChunk> provider = Sinks.many().unicast().onBackpressureBuffer();
        AetherChatModel model = modelStreaming(provider.asFlux().doOnCancel(() -> cancelled.set(true)));

        StepVerifier.create(model.stream(new Prompt("hello")).map(AetherChatModelStreamingTest::textOf))
                .then(() -> provider.tryEmitNext(text("Hel")))
                .expectNext("Hel")
                .thenCancel()
                .verify(TIMEOUT);

        assertThat(cancelled).isTrue();
    }

    @Test
    void cancellingReachesTheProviderThroughTheRouter() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("one two three four").streamedAs(Streaming.byWord()));
        AetherTestGateway gateway = AetherTestGateway.of(primary);

        String first = chatModelOn(gateway).stream(new Prompt("count")).map(AetherChatModelStreamingTest::textOf).blockFirst(TIMEOUT);

        assertThat(first).isEqualTo("one ");
        assertThat(gateway.providerInteractions()).singleElement()
                .isInstanceOfSatisfying(ProviderInteraction.Stream.class, exchange -> {
                    assertThat(exchange.cancelled()).isTrue();
                    assertThat(exchange.chunks()).hasSizeLessThan(4);
                });
    }

    @Test
    void nothingIsSentUntilTheStreamIsSubscribedAndEachSubscriptionIsOneCall() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("ok");
        Flux<ChatResponse> stream = chatModelOn(AetherTestGateway.of(primary)).stream(new Prompt("hello"));

        assertThat(primary.callCount()).isZero();
        stream.blockLast(TIMEOUT);
        stream.blockLast(TIMEOUT);
        assertThat(primary.callCount()).isEqualTo(2);
    }

    @Test
    void theLastChunkCarriesTheFinishReasonAndTheUsage() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(
                Reply.text("one two three").usage(12, 3).finishReason("length").streamedAs(Streaming.byWord()));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        List<ChatResponse> responses = model.stream(new Prompt("count")).collectList().block(TIMEOUT);

        assertThat(responses).hasSize(3);
        assertThat(responses.getFirst().getResult().getMetadata().getFinishReason()).isNull();
        assertThat(responses.getFirst().getMetadata().getUsage().getTotalTokens()).isZero();
        ChatResponse last = responses.getLast();
        assertThat(last.getResult().getMetadata().getFinishReason()).isEqualTo("length");
        assertThat(last.getMetadata().getUsage().getPromptTokens()).isEqualTo(12);
        assertThat(last.getMetadata().getUsage().getCompletionTokens()).isEqualTo(3);
        assertThat(last.getMetadata().getId()).isNotBlank();
    }

    @Test
    void aLastChunkWithoutAFinishReasonMeansStop() {
        AetherChatModel model = modelStreaming(Flux.just(text("Hi"), new StreamChunk("chatcmpl-1", 0, "", true)));

        List<ChatResponse> responses = model.stream(new Prompt("hello")).collectList().block(TIMEOUT);

        assertThat(responses.getLast().getResult().getMetadata().getFinishReason()).isEqualTo("stop");
    }

    @Test
    void aStreamFailsOverBeforeItsFirstChunkAndSaysWhoServedIt() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies(Reply.text("from the fallback").streamedAs(Streaming.byWord()));
        AetherTestGateway gateway = AetherTestGateway.of(primary, fallback);

        List<ChatResponse> responses = chatModelOn(gateway).stream(new Prompt("hello")).collectList().block(TIMEOUT);

        assertThat(responses).extracting(AetherChatModelStreamingTest::textOf).containsExactly("from ", "the ", "fallback");
        assertThat(responses.getLast().getMetadata().<String>get(AetherMetadata.PROVIDER)).isEqualTo("fallback");
        assertThat(responses.getLast().getMetadata().<List<String>>get(AetherMetadata.FAILOVER_CHAIN)).containsExactly("primary", "fallback");
        assertThatAether(gateway).failedOverFrom("primary").to("fallback").madeNoExternalProviderCalls();
    }

    @Test
    void aStreamThatEndsOnToolCallsWithoutAFinishReasonFinishesWithToolCalls() {
        AetherChatModel model = modelStreaming(Flux.just(
                toolFragment(0, "call_a", "lookup_order", "{\"orderId\":42}"),
                new StreamChunk("chatcmpl-1", 0, "", true)));

        List<ChatResponse> responses = model.stream(new Prompt("Where is order 42?")).collectList().block(TIMEOUT);

        assertThat(responses).singleElement().satisfies(response -> {
            assertThat(response.getResult().getOutput().getToolCalls()).hasSize(1);
            assertThat(response.getResult().getMetadata().getFinishReason()).isEqualTo("tool_calls");
        });
    }

    @Test
    void aToolCallWithoutArgumentsIsGivenAnEmptyJsonObjectSoItCanBeBound() {
        AetherChatModel model = modelStreaming(Flux.just(
                toolFragment(0, "call_a", "list_orders", null),
                new StreamChunk("chatcmpl-1", 0, "", true, List.of(), "tool_calls", null)));

        List<ChatResponse> responses = model.stream(new Prompt("Which orders are open?")).collectList().block(TIMEOUT);

        assertThat(responses.getLast().getResult().getOutput().getToolCalls())
                .containsExactly(new AssistantMessage.ToolCall("call_a", "function", "list_orders", "{}"));
    }

    @Test
    void usageReportedBeforeTheLastChunkIsNotLost() {
        AetherChatModel model = modelStreaming(Flux.just(
                text("Refunds"),
                new StreamChunk("chatcmpl-1", 0, "", false, List.of(), null, Usage.of(9, 3)),
                new StreamChunk("chatcmpl-1", 0, "", true)));

        List<ChatResponse> responses = model.stream(new Prompt("How long do refunds take?")).collectList().block(TIMEOUT);

        assertThat(responses).hasSize(3);
        assertThat(responses.get(1).getMetadata().getUsage().getTotalTokens()).isEqualTo(12);
    }

    @Test
    void aToolCallStreamedInFragmentsIsEmittedOnceAndWhole() {
        AetherChatModel model = modelStreaming(Flux.just(
                toolFragment(0, "call_a", "lookup_order", "{\"order"),
                toolFragment(0, null, null, "Id\":42}"),
                toolFragment(1, "call_b", "lookup_customer", ""),
                toolFragment(1, null, null, "{\"id\":7}"),
                new StreamChunk("chatcmpl-1", 0, "", true, List.of(), "tool_calls", Usage.of(20, 10))));

        List<ChatResponse> responses = model.stream(new Prompt("Where is order 42?")).collectList().block(TIMEOUT);

        assertThat(responses).singleElement().satisfies(response -> {
            assertThat(response.getResult().getOutput().getToolCalls()).containsExactly(
                    new AssistantMessage.ToolCall("call_a", "function", "lookup_order", "{\"orderId\":42}"),
                    new AssistantMessage.ToolCall("call_b", "function", "lookup_customer", "{\"id\":7}"));
            assertThat(response.getResult().getMetadata().getFinishReason()).isEqualTo("tool_calls");
            assertThat(response.getMetadata().getUsage().getTotalTokens()).isEqualTo(30);
        });
    }

    @Test
    void toolCallsAreNotLostWhenTheStreamEndsWithoutAClosingChunk() {
        AetherChatModel model = modelStreaming(Flux.just(text("Checking"), toolFragment(0, "call_a", "lookup_order", "{}")));

        List<ChatResponse> responses = model.stream(new Prompt("Where is order 42?")).collectList().block(TIMEOUT);

        assertThat(responses).hasSize(2);
        assertThat(responses.getLast().getResult().getOutput().getToolCalls())
                .containsExactly(new AssistantMessage.ToolCall("call_a", "function", "lookup_order", "{}"));
        assertThat(responses.getLast().getResult().getMetadata().getFinishReason()).isEqualTo("tool_calls");
    }

    @Test
    void theAttemptsOfAStreamRetriedOnThePrimaryAndServedByTheFallbackAreEveryProviderCall() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies(Reply.text("from the fallback").streamedAs(Streaming.byWord()));
        AetherTestGateway gateway = AetherTestGateway.builder().providers(primary, fallback).maxRetriesPerProvider(1).build();

        List<ChatResponse> responses = chatModelOn(gateway).stream(new Prompt("hello")).collectList().block(TIMEOUT);

        assertThatAether(gateway).attempted("primary", "primary", "fallback");
        assertThat(responses.getLast().getMetadata().<Integer>get(AetherMetadata.ATTEMPTS)).isEqualTo(3);
    }

    @Test
    void everyProviderDownFailsTheStreamWithATransientErrorThatKeepsItsCause() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        MockLlm fallback = MockLlm.named("fallback").alwaysFails(Failure.connectionReset());
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary, fallback));

        StepVerifier.create(model.stream(new Prompt("hello")))
                .expectErrorSatisfies(failure -> assertThat(failure)
                        .isInstanceOf(TransientAiException.class)
                        .hasCauseInstanceOf(ProviderStreamException.class)
                        .isInstanceOfSatisfying(AetherTransientAiException.class, transientFailure -> {
                            assertThat(transientFailure.errorCode()).isEqualTo("no_healthy_provider");
                            assertThat(transientFailure.httpStatus()).isEqualTo(502);
                            assertThat(transientFailure.failoverChain()).containsExactly("primary", "fallback");
                        }))
                .verify(TIMEOUT);
    }

    @Test
    void aStreamNobodyCouldServeSaysHowLongTheProvidersAskedToWait() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.rateLimited(Duration.ofSeconds(7)));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        StepVerifier.create(model.stream(new Prompt("hello")))
                .expectErrorSatisfies(failure -> assertThat(failure).isInstanceOfSatisfying(AetherTransientAiException.class,
                        busy -> assertThat(busy.retryAfter()).contains(Duration.ofSeconds(7))))
                .verify(TIMEOUT);
    }

    @Test
    void aStreamTheProviderRejectsFailsWithANonTransientError() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.status(400).message("messages: too long"));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        StepVerifier.create(model.stream(new Prompt("hello")))
                .expectErrorSatisfies(failure -> assertThat(failure)
                        .isInstanceOf(NonTransientAiException.class)
                        .hasCauseInstanceOf(ProviderStreamException.class)
                        .isInstanceOfSatisfying(AetherNonTransientAiException.class,
                                rejected -> assertThat(rejected.httpStatus()).isEqualTo(400)))
                .verify(TIMEOUT);
    }

    @Test
    void aConnectionLostMidStreamDeliversWhatArrivedThenATransientError() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(
                Reply.text("one two three four").streamedAs(Streaming.byWord().dropAfter(2)));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        StepVerifier.create(model.stream(new Prompt("count")).map(AetherChatModelStreamingTest::textOf))
                .expectNext("one ", "two ")
                .expectErrorSatisfies(failure -> assertThat(failure)
                        .isInstanceOf(AetherTransientAiException.class)
                        .hasCauseInstanceOf(ProviderStreamException.class))
                .verify(TIMEOUT);
    }

    @Test
    void aMalformedChunkMidStreamIsATransientFailure() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(
                Reply.text("one two three").streamedAs(Streaming.byWord().failAfter(1, Failure.malformedResponse())));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        StepVerifier.create(model.stream(new Prompt("count")))
                .expectNextCount(1)
                .expectError(AetherTransientAiException.class)
                .verify(TIMEOUT);
    }

    @Test
    void anErrorThatIsNotAProviderFailureReachesTheSubscriberUnchanged() {
        IllegalStateException bug = new IllegalStateException("not a provider failure");
        AetherChatModel model = modelStreaming(Flux.concat(Flux.just(text("one")), Flux.error(bug)));

        StepVerifier.create(model.stream(new Prompt("count")))
                .expectNextCount(1)
                .expectErrorSatisfies(failure -> assertThat(failure).isSameAs(bug))
                .verify(TIMEOUT);
    }

    @Test
    void everyResponseNamesTheParametersTheProviderIgnored() {
        MockLlm primary = MockLlm.named("primary").ignores(RequestParameter.PRESENCE_PENALTY).alwaysReplies("one two");
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        List<ChatResponse> responses = model.stream(new Prompt("hello", ChatOptions.builder().presencePenalty(0.5).build()))
                .collectList().block(TIMEOUT);

        assertThat(primary.lastRequest().options().presencePenalty()).isEqualTo(0.5);
        assertThat(responses).isNotEmpty().allSatisfy(response ->
                assertThat(response.getMetadata().<List<String>>get(AetherMetadata.IGNORED_PARAMETERS)).containsExactly("presence_penalty"));
    }

    @Test
    void chatClientStreamsContent() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("one two three").streamedAs(Streaming.byWord()));
        AetherChatModel model = chatModelOn(AetherTestGateway.of(primary));

        List<String> content = ChatClient.create(model).prompt().user("count").stream().content().collectList().block(TIMEOUT);

        assertThat(content).containsExactly("one ", "two ", "three");
    }

    @Test
    void theErrorOfAStreamWithNoRouteToAttributeCarriesEveryComponentTheFailureKnows() {
        ProviderStreamException refusedKey = new ProviderStreamException(401, "provider_auth_failed", "refused", true,
                Optional.empty(), Optional.of(Usage.of(5, 1)), Optional.of("invalid_api_key"));
        ProviderStreamException rateLimited = new ProviderStreamException(429, "rate_limited", "slow down", true,
                Optional.of(Duration.ofSeconds(3)), Optional.of(Usage.of(5, 1)), Optional.empty());

        assertThat(componentsOf(errorStreaming(refusedKey))).isEqualTo(unattributed("provider_auth_failed", "refused", 401,
                Optional.empty(), Optional.of("invalid_api_key")));
        assertThat(componentsOf(errorStreaming(rateLimited))).isEqualTo(unattributed("rate_limited", "slow down", 429,
                Optional.of(Duration.ofSeconds(3)), Optional.empty()));
    }

    private static ProviderResponse.ProviderError errorStreaming(ProviderStreamException failure) {
        Throwable thrown = catchThrowable(() -> modelStreaming(Flux.error(failure)).stream(new Prompt("hi")).blockLast(TIMEOUT));
        return ((AetherFailure) thrown).error();
    }

    /** Keyed by component name, so that a component added to the record fails the test until it is given a value here. */
    private static Map<String, Object> unattributed(String errorCode, String message, int httpStatus, Optional<Duration> retryAfter,
                                                    Optional<String> providerCode) {
        return Map.ofEntries(
                entry("errorCode", errorCode),
                entry("message", message),
                entry("httpStatus", httpStatus),
                entry("retryable", true),
                entry("attemptCount", 1),
                entry("failoverChain", List.of()),
                entry("upstreamAttempts", 1),
                entry("retryAfter", retryAfter),
                entry("usage", Optional.of(Usage.of(5, 1))),
                entry("providerCode", providerCode),
                entry("endedBy", Optional.empty()));
    }

    private static Map<String, Object> componentsOf(ProviderResponse.ProviderError error) {
        return Stream.of(ProviderResponse.ProviderError.class.getRecordComponents())
                .collect(Collectors.toMap(RecordComponent::getName, component -> read(component, error)));
    }

    private static Object read(RecordComponent component, ProviderResponse.ProviderError error) {
        try {
            return component.getAccessor().invoke(error);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void chatClientRunsAToolInTheMiddleOfAStream() {
        MockLlm primary = MockLlm.named("primary");
        primary.when(request().matching("carries a tool result", AetherChatModelStreamingTest::carriesAToolResult))
                .thenReply(Reply.text("Order 42 has shipped").streamedAs(Streaming.byWord()));
        primary.when(request().hasTool("lookup_order")).thenToolCall("lookup_order", "{\"orderId\":42}");
        OrderTools tools = new OrderTools();

        List<String> content = ChatClient.create(chatModelOn(AetherTestGateway.of(primary))).prompt()
                .user("Where is order 42?").tools(tools).stream().content().collectList().block(TIMEOUT);

        assertThat(String.join("", content)).isEqualTo("Order 42 has shipped");
        assertThat(tools.lookedUp).containsExactly(42);
        assertThat(primary.requests()).hasSize(2).allMatch(ChatCompletionRequest::stream);
        assertThat(primary.lastRequest().messages()).extracting(message -> message.role()).containsExactly("user", "assistant", "tool");
    }

    private static boolean carriesAToolResult(ChatCompletionRequest request) {
        return request.messages().stream().anyMatch(message -> "tool".equals(message.role()));
    }
}
