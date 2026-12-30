package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAttemptObserver;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** The log joins an attempt with what its provider was asked. That works because the router calls a provider on the thread it announced the attempt on. */
class AttemptsMeetTheirProviderTest {

    /** Notes the thread it is called on. */
    private record OnItsThread(ProviderAdapter answers, List<Thread> calledOn) implements ProviderAdapter {

        @Override
        public String providerName() {
            return answers.providerName();
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calledOn.add(Thread.currentThread());
            return answers.invoke(request);
        }

        @Override
        public Flow.Publisher<StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calledOn.add(Thread.currentThread());
            return answers.invokeStreaming(request);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            calledOn.add(Thread.currentThread());
            return answers.embed(request);
        }
    }

    private final List<Thread> announcedOn = new CopyOnWriteArrayList<>();
    private final List<Thread> calledOn = new CopyOnWriteArrayList<>();
    private final ProviderAttemptObserver announcements = attempt -> {
        announcedOn.add(Thread.currentThread());
        return outcome -> {
        };
    };

    private AetherTestGateway gateway() {
        return AetherTestGateway.builder().maxRetriesPerProvider(1).providers(
                new OnItsThread(MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable()).embeddingsFail(Failure.serviceUnavailable()), calledOn),
                new OnItsThread(MockLlm.named("fallback").alwaysReplies("hi").embeds(3), calledOn)).build();
    }

    private static ChatCompletionRequest asking(String question, boolean streamed) {
        return new ChatCompletionRequest("chat", List.of(ChatMessage.user(question)), streamed);
    }

    @Test
    void aProviderIsCalledOnTheThreadItsAttemptWasAnnouncedOn() {
        AetherTestGateway gateway = gateway();

        gateway.complete(asking("hello", false), announcements);
        StreamResult.of(gateway.stream(asking("hello", true), announcements));
        gateway.embed(new EmbeddingRequest("embed", List.of("hello"), null), announcements);

        assertThat(calledOn).isNotEmpty().isSubsetOf(announcedOn);
        assertThat(gateway.calls()).hasSize(3).allSatisfy(call -> assertThat(call.attempts()).filteredOn(Attempt::reachedAProvider).isNotEmpty()
                .allSatisfy(attempt -> assertThat(attempt.interaction()).hasValueSatisfying(
                        interaction -> assertThat(interaction.provider()).isEqualTo(attempt.provider()))));
    }

    @Test
    void attemptsOfCallsAtTheSameTimeAreNotMixedUp() throws Exception {
        AetherTestGateway gateway = gateway();
        try (ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> calls = new ArrayList<>();
            IntStream.range(0, 60).forEach(number -> calls.add(callers.submit(() -> number % 2 == 0
                    ? gateway.chat("chat", "question " + number) : StreamResult.of(gateway.stream(asking("question " + number, true))))));
            for (Future<?> call : calls) {
                call.get();
            }
        }

        assertThat(gateway.calls()).hasSize(60).allSatisfy(call -> assertThat(call.attempts())
                .allMatch(attempt -> !attempt.reachedAProvider() || attempt.interaction().isPresent())
                .flatMap(attempt -> attempt.interaction().stream().map(AttemptsMeetTheirProviderTest::questionOf).toList()).hasSizeBetween(1, 3)
                .doesNotContainNull().satisfies(asked -> assertThat(asked.stream().distinct()).hasSize(1)));
    }

    private static String questionOf(ProviderInteraction interaction) {
        return switch (interaction) {
            case ProviderInteraction.Chat chat -> chat.request().messages().getLast().content();
            case ProviderInteraction.Stream stream -> stream.request().messages().getLast().content();
            case ProviderInteraction.Embedding embedding -> embedding.request().inputs().getLast();
        };
    }
}
