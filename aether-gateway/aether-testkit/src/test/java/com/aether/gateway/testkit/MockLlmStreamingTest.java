package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.ToolCallDelta;
import com.aether.gateway.core.domain.Usage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Flow;

import static com.aether.gateway.testkit.RequestMatchers.anyRequest;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MockLlmStreamingTest {

    private static ChatCompletionRequest streaming(String message) {
        return new ChatCompletionRequest("gpt-4o", List.of(new ChatMessage("user", message)), true);
    }

    private static StreamResult stream(MockLlm llm) {
        return StreamResult.of(llm.invokeStreaming(streaming("hi")));
    }

    @Test
    void streamsAReplyOneWordPerChunkByDefault() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("Refund approved today");

        StreamResult result = stream(llm);

        assertThat(result.completed()).isTrue();
        assertThat(result.chunks()).extracting(StreamChunk::deltaContent).containsExactly("Refund ", "approved ", "today");
        assertThat(result.text()).isEqualTo("Refund approved today");
    }

    @Test
    void theLastChunkCarriesTheFinishReasonAndUsage() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies(Reply.text("Refund approved").usage(12, 4));

        List<StreamChunk> chunks = stream(llm).chunks();

        assertThat(chunks).extracting(StreamChunk::last).containsExactly(false, true);
        assertThat(chunks).extracting(StreamChunk::index).containsExactly(0, 1);
        assertThat(chunks).extracting(StreamChunk::id).containsOnly("mock-primary-1");
        assertThat(chunks.get(0).finishReason()).isNull();
        assertThat(chunks.get(0).usage()).isNull();
        assertThat(chunks.get(1).finishReason()).isEqualTo("stop");
        assertThat(chunks.get(1).usage()).isEqualTo(Usage.of(12, 4));
    }

    @Test
    void splitsAReplyIntoTheNumberOfChunksAsked() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies(Reply.text("abcdefghij").streamedAs(Streaming.chunks(3)));

        assertThat(stream(llm).chunks()).extracting(StreamChunk::deltaContent).containsExactly("abcd", "efgh", "ij");
    }

    @Test
    void splitsAReplyIntoChunksOfAFixedSize() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies(Reply.text("abcdefg").streamedAs(Streaming.chunkSize(3)));

        assertThat(stream(llm).chunks()).extracting(StreamChunk::deltaContent).containsExactly("abc", "def", "g");
    }

    @Test
    void aMockCanSetTheChunkingForAllItsReplies() {
        MockLlm llm = MockLlm.named("primary").streamsAs(Streaming.chunks(2)).alwaysReplies("abcdef");

        assertThat(stream(llm).chunks()).extracting(StreamChunk::deltaContent).containsExactly("abc", "def");
    }

    @Test
    void streamsAToolCallAsDeltasThenAFinalChunk() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(anyRequest()).thenToolCall("lookup_order", "{\"id\":42}");

        List<StreamChunk> chunks = stream(llm).chunks();

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(0).toolCallDeltas()).containsExactly(new ToolCallDelta(0, "call_1", "lookup_order", "{\"id\":42}"));
        assertThat(chunks.get(1).last()).isTrue();
        assertThat(chunks.get(1).finishReason()).isEqualTo("tool_calls");
    }

    @Test
    void aSlowStreamSpendsItsDelaysOnTheVirtualClockWithoutSleeping() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies(Reply.text("one two three")
                .after(Duration.ofSeconds(2))
                .streamedAs(Streaming.byWord().delayBetweenChunks(Duration.ofSeconds(10))));
        Instant before = llm.clock().instant();
        long startedNanos = System.nanoTime();

        StreamResult result = stream(llm);

        assertThat(result.text()).isEqualTo("one two three");
        assertThat(Duration.between(before, llm.clock().instant())).isEqualTo(Duration.ofSeconds(22));
        assertThat(Duration.ofNanos(System.nanoTime() - startedNanos)).isLessThan(Duration.ofSeconds(5));
    }

    @Test
    void aStreamCanDropAfterSomeChunksLikeAConnectionLostMidBody() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies(Reply.text("one two three four").streamedAs(Streaming.byWord().dropAfter(2)));

        StreamResult result = stream(llm);

        assertThat(result.completed()).isFalse();
        assertThat(result.chunks()).extracting(StreamChunk::deltaContent).containsExactly("one ", "two ");
        assertThat(result.chunks()).extracting(StreamChunk::last).containsOnly(false);
        assertThat(result.error().orElseThrow()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(502);
            assertThat(failure.errorCode()).isEqualTo("provider_connection_lost");
            assertThat(failure.retryable()).isTrue();
        });
    }

    @Test
    void aStreamCanTurnMalformedAfterSomeChunks() {
        MockLlm llm = MockLlm.named("primary")
                .alwaysReplies(Reply.text("one two three").streamedAs(Streaming.byWord().failAfter(1, Failure.malformedResponse())));

        StreamResult result = stream(llm);

        assertThat(result.chunks()).extracting(StreamChunk::deltaContent).containsExactly("one ");
        assertThat(result.error().orElseThrow()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(502);
            assertThat(failure.errorCode()).isEqualTo("provider_invalid_response");
            assertThat(failure.retryable()).isTrue();
        });
    }

    @Test
    void aStreamThatFailsBeforeItsFirstChunkFailsLikeTheRequestDid() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies(Reply.text("one two").streamedAs(Streaming.byWord().dropAfter(0)));

        StreamResult result = stream(llm);

        assertThat(result.chunks()).isEmpty();
        assertThat(result.error().orElseThrow()).isInstanceOfSatisfying(ProviderStreamException.class, failure -> {
            assertThat(failure.httpStatus()).isEqualTo(502);
            assertThat(failure.errorCode()).isEqualTo("provider_unreachable");
            assertThat(failure.retryable()).isTrue();
        });
    }

    @Test
    void anHttpStatusCannotArriveOnceAStreamHasStarted() {
        assertThatThrownBy(() -> Streaming.byWord().failAfter(2, Failure.serviceUnavailable()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("A provider cannot send an HTTP status after its stream has started");
    }

    @Test
    void chunkingAndMidStreamFailuresDoNotAffectANonStreamingCall() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies(Reply.text("one two three").streamedAs(Streaming.byWord().dropAfter(1)));

        assertThat(new ChatResult(llm.invoke(Requests.user("hi"))).text()).isEqualTo("one two three");
    }

    @Test
    void anUnmatchedStreamingRequestFailsLoudlyToo() {
        MockLlm llm = MockLlm.named("primary");

        assertThatThrownBy(() -> llm.invokeStreaming(streaming("hi")))
                .isInstanceOf(UnmatchedRequestError.class)
                .hasMessageContaining("received a streaming chat request that no scripted rule matches")
                .hasMessageContaining("stream: true");
    }

    @Test
    void emitsOnlyAsManyChunksAsTheSubscriberAsksFor() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("one two three");
        List<String> received = new ArrayList<>();
        Flow.Subscription[] subscription = new Flow.Subscription[1];
        boolean[] completed = new boolean[1];

        llm.invokeStreaming(streaming("hi")).subscribe(new Flow.Subscriber<>() {
            @Override
            public void onSubscribe(Flow.Subscription s) {
                subscription[0] = s;
            }

            @Override
            public void onNext(StreamChunk chunk) {
                received.add(chunk.deltaContent());
            }

            @Override
            public void onError(Throwable throwable) {
            }

            @Override
            public void onComplete() {
                completed[0] = true;
            }
        });

        assertThat(received).isEmpty();
        subscription[0].request(2);
        assertThat(received).containsExactly("one ", "two ");
        assertThat(completed[0]).isFalse();
        subscription[0].request(1);
        assertThat(received).containsExactly("one ", "two ", "three");
        assertThat(completed[0]).isTrue();
    }

    @Test
    void stopsEmittingWhenTheSubscriberCancels() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("one two three");
        List<String> received = new ArrayList<>();

        llm.invokeStreaming(streaming("hi")).subscribe(new Flow.Subscriber<>() {
            private Flow.Subscription subscription;

            @Override
            public void onSubscribe(Flow.Subscription s) {
                subscription = s;
                s.request(Long.MAX_VALUE);
            }

            @Override
            public void onNext(StreamChunk chunk) {
                received.add(chunk.deltaContent());
                subscription.cancel();
            }

            @Override
            public void onError(Throwable throwable) {
            }

            @Override
            public void onComplete() {
                received.add("<completed>");
            }
        });

        assertThat(received).containsExactly("one ");
    }

    @Test
    void recordsStreamingRequestsInTheSameHistory() {
        MockLlm llm = MockLlm.named("primary").alwaysReplies("ok");

        stream(llm);

        assertThat(llm.requests()).containsExactly(streaming("hi"));
    }
}
