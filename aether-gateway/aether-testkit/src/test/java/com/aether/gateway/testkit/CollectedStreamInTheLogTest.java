package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.StreamCollector;
import com.aether.gateway.testkit.cassette.CassetteMode;
import com.aether.gateway.testkit.cassette.CassetteSession;
import com.aether.gateway.testkit.cassette.CassetteStore;
import com.aether.gateway.testkit.cassette.RecordingEnvironment;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** A reader that has the last chunk stops listening. That is how an answer ends, not a call that was given up. */
class CollectedStreamInTheLogTest {

    private static ProviderResponse collect(Flow.Publisher<StreamChunk> stream, boolean waiting) {
        return waiting ? StreamCollector.ignoringText().collect(stream) : StreamCollector.ignoringText().collectAsync(stream).join();
    }

    private static ChatCompletionRequest question() {
        return ChatCompletionRequest.builder("gpt-4o").user("Where is it?").streamed().build();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aCollectedStreamIsACallThatSucceeded(boolean waiting) {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("On its way"));

        ProviderResponse answer = collect(gateway.stream(question()), waiting);

        assertThat(answer).isInstanceOfSatisfying(Completion.class, whole -> {
            assertThat(whole.message().content()).isEqualTo("On its way");
            assertThat(gateway.lastCall().usage()).isEqualTo(whole.response().usage());
        });
        assertThat(gateway.lastCall().errorCode()).isEmpty();
        assertThat(gateway.lastCall().servedBy()).contains("primary");
        assertThat(gateway.providerInteractions()).singleElement().isInstanceOfSatisfying(ProviderInteraction.Stream.class, stream -> {
            assertThat(stream.cancelled()).isFalse();
            assertThat(stream.error()).isEmpty();
            assertThat(stream.chunks().getLast().last()).isTrue();
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aCollectedStreamIsRecordedAsCompleted(boolean waiting) {
        CassetteStore store = CassetteStore.inMemory();
        MockLlm live = MockLlm.named("primary").alwaysReplies("On its way");
        try (CassetteSession session = CassetteSession.builder().store(store).name("collected").mode(CassetteMode.RECORD)
                .environment(RecordingEnvironment.of(key -> null, key -> null)).open()) {
            collect(session.stream("primary", question(), () -> live.invokeStreaming(question())), waiting);
        }

        assertThat(store.read("collected")).hasValueSatisfying(cassette -> assertThat(cassette).contains("\"end\": \"completed\""));
    }

    @Test
    void aStreamThatIsGivenUpBeforeItsLastChunkIsStillCancelled() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary").alwaysReplies("On its way"));
        AtomicReference<Flow.Subscription> given = new AtomicReference<>();

        gateway.stream(question()).subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription subscription) {
                given.set(subscription);
                subscription.request(1);
            }

            @Override
            public void onNext(StreamChunk chunk) {
                given.get().cancel();
            }

            @Override
            public void onError(Throwable failure) {
            }

            @Override
            public void onComplete() {
            }
        });

        assertThat(gateway.lastCall().errorCode()).contains("cancelled");
        assertThat(gateway.providerInteractions()).singleElement().isInstanceOfSatisfying(ProviderInteraction.Stream.class,
                stream -> assertThat(stream.cancelled()).isTrue());
    }
}
