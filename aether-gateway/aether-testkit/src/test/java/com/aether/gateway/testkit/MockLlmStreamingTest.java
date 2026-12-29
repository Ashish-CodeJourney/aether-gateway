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

    private static List<ToolCallDelta> deltasOf(StreamResult result) {
        return result.chunks().stream().flatMap(chunk -> chunk.toolCallDeltas().stream()).toList();
    }

    @Test
    void streamsAToolCallAsItsNameThenFragmentsOfItsArgumentsThenAFinalChunk() {
        MockLlm llm = MockLlm.named("primary");
        llm.when(anyRequest()).thenToolCall("lookup_order", "{\"id\":\"A-1042\"}");

        List<StreamChunk> chunks = stream(llm).chunks();

        assertThat(chunks).extracting(StreamChunk::index).containsExactly(0, 1, 2, 3);
        assertThat(chunks.stream().limit(3).map(StreamChunk::toolCallDeltas)).containsExactly(
                List.of(new ToolCallDelta(0, "call_1", "lookup_order", "")),
                List.of(new ToolCallDelta(0, null, null, "{\"id\":\"A")),
                List.of(new ToolCallDelta(0, null, null, "-1042\"}")));
        assertThat(chunks.get(3).last()).isTrue();
        assertThat(chunks.get(3).finishReason()).isEqualTo("tool_calls");
    }

    @Test
    void toolCallArgumentsAreCutAsTheTextIs() {
        Reply reply = Reply.text("abcd").andToolCall("one", "123456").andToolCall("two", "12");

        List<ToolCallDelta> inTwo = deltasOf(stream(MockLlm.named("primary").alwaysReplies(reply.streamedAs(Streaming.chunks(2)))));
        List<ToolCallDelta> byFour = deltasOf(stream(MockLlm.named("primary").alwaysReplies(reply.streamedAs(Streaming.chunkSize(4)))));

        assertThat(inTwo).containsExactly(
                new ToolCallDelta(0, "call_1", "one", ""), new ToolCallDelta(0, null, null, "123"), new ToolCallDelta(0, null, null, "456"),
                new ToolCallDelta(1, "call_2", "two", ""), new ToolCallDelta(1, null, null, "1"), new ToolCallDelta(1, null, null, "2"));
        assertThat(byFour).extracting(ToolCallDelta::argumentsFragment).containsExactly("", "1234", "56", "", "12");
    }

    @Test
    void aStreamCanBreakInTheMiddleOfAToolCallsArguments() {
        StreamResult result = stream(MockLlm.named("primary")
                .alwaysReplies(Reply.toolCall("lookup_order", "{\"id\":\"A-1042\"}").streamedAs(Streaming.byWord().dropAfter(2))));

        assertThat(result.completed()).isFalse();
        assertThat(deltasOf(result)).extracting(ToolCallDelta::argumentsFragment).containsExactly("", "{\"id\":\"A");
    }

    @Test
    void aToolCallCanStillArriveWhole() {
        StreamResult result = stream(MockLlm.named("primary")
                .alwaysReplies(Reply.toolCall("lookup_order", "{\"id\":42}")
                        .streamedAs(Streaming.byWord().wholeToolCalls().delayBetweenChunks(Duration.ofSeconds(1)))));

        assertThat(deltasOf(result)).containsExactly(new ToolCallDelta(0, "call_1", "lookup_order", "{\"id\":42}"));
        assertThat(result.chunks()).hasSize(2);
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
