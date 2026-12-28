package com.aether.gateway.core.domain;

import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.ProviderResponse.ProviderError;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Reading a stream gives its text as it arrives and, at the end, what the
 * same call would have returned without streaming: an answer or an error.
 */
@Timeout(20)
class StreamCollectorTest {

    private static final Usage USAGE = Usage.of(10, 5);
    private static final StreamAttribution SERVED = new StreamAttribution("primary", 2, List.of("backup", "primary"), 3, "gpt-5-mini",
            Optional.of(USAGE), false, Set.of(RequestParameter.SEED));

    /** Sends the chunks one by one as they are asked for, then ends; on its own thread when {@code threaded}. */
    private static final class Source implements AttributedStream {
        private final List<StreamChunk> chunks;
        private final Consumer<Flow.Subscriber<? super StreamChunk>> ending;
        private final boolean threaded;
        private final Optional<StreamAttribution> attribution;
        private final AtomicLong mostAskedForAtOnce = new AtomicLong();
        private final AtomicLong sent = new AtomicLong();
        private final CountDownLatch cancelled = new CountDownLatch(1);

        private Source(List<StreamChunk> chunks, Consumer<Flow.Subscriber<? super StreamChunk>> ending, boolean threaded,
                       Optional<StreamAttribution> attribution) {
            this.chunks = chunks;
            this.ending = ending;
            this.threaded = threaded;
            this.attribution = attribution;
        }

        static Source of(StreamChunk... chunks) {
            return new Source(List.of(chunks), Flow.Subscriber::onComplete, false, Optional.of(SERVED));
        }

        Source endingWith(Consumer<Flow.Subscriber<? super StreamChunk>> other) {
            return new Source(chunks, other, threaded, attribution);
        }

        Source onItsOwnThread() {
            return new Source(chunks, ending, true, attribution);
        }

        Source notRouted() {
            return new Source(chunks, ending, threaded, Optional.empty());
        }

        boolean isCancelled() {
            try {
                return cancelled.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        public Optional<StreamAttribution> attribution() {
            return attribution;
        }

        @Override
        public void subscribe(Flow.Subscriber<? super StreamChunk> subscriber) {
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long count) {
                    mostAskedForAtOnce.accumulateAndGet(count, Math::max);
                    Runnable next = () -> send(subscriber);
                    if (threaded) {
                        Thread.ofVirtual().name("the-stream").start(next);
                    } else {
                        next.run();
                    }
                }

                @Override
                public void cancel() {
                    cancelled.countDown();
                }
            });
        }

        private void send(Flow.Subscriber<? super StreamChunk> subscriber) {
            int next = (int) sent.getAndIncrement();
            if (next < chunks.size()) {
                subscriber.onNext(chunks.get(next));
            } else if (next == chunks.size()) {
                ending.accept(subscriber);
            }
        }
    }

    private static StreamChunk text(String text) {
        return new StreamChunk("c1", 0, text, false);
    }

    private static StreamChunk last(String finishReason) {
        return new StreamChunk("c1", 0, "", true, List.of(), finishReason, USAGE);
    }

    private static StreamChunk tools(ToolCallDelta... deltas) {
        return new StreamChunk("c1", 0, "", false, List.of(deltas), null);
    }

    private static Completion completionOf(Flow.Publisher<StreamChunk> stream) {
        ProviderResponse response = StreamCollector.ignoringText().collect(stream);
        assertThat(response).isInstanceOf(Completion.class);
        return (Completion) response;
    }

    private static ProviderError errorOf(Flow.Publisher<StreamChunk> stream) {
        ProviderResponse response = StreamCollector.ignoringText().collect(stream);
        assertThat(response).isInstanceOf(ProviderError.class);
        return (ProviderError) response;
    }

    @Test
    void theTextIsHandedOverAsItArrivesAndTheAnswerHasAllOfIt() {
        List<String> pieces = new ArrayList<>();

        ProviderResponse response = StreamCollector.onText(pieces::add).collect(Source.of(text("On "), text("its "), text("way."), last("stop")));

        assertThat(pieces).containsExactly("On ", "its ", "way.");
        assertThat(response).isInstanceOfSatisfying(Completion.class, answer -> {
            assertThat(answer.message()).isEqualTo(ChatMessage.assistant("On its way."));
            assertThat(answer.response().choices()).containsExactly(new ChatCompletionChoice(0, answer.message(), "stop"));
        });
    }

    @Test
    @SuppressWarnings("deprecation")
    void theAnswerSaysWhoServedItWhatItUsedAndWhatWasIgnored() {
        Completion answer = completionOf(Source.of(text("Hi"), last("stop")));

        assertThat(answer.servedByProvider()).isEqualTo("primary");
        assertThat(answer.servedModel()).isEqualTo("gpt-5-mini");
        assertThat(answer.attemptCount()).isEqualTo(2);
        assertThat(answer.upstreamAttempts()).isEqualTo(3);
        assertThat(answer.failoverChain()).containsExactly("backup", "primary");
        assertThat(answer.ignoredParameters()).containsExactly(RequestParameter.SEED);
        assertThat(answer.cacheHit()).isFalse();
        assertThat(answer.response().usage()).isEqualTo(USAGE);
        assertThat(answer.response().id()).isEqualTo("c1");
        assertThat(answer.response().model()).isEqualTo("gpt-5-mini");
        assertThat(answer.response().object()).isEqualTo("chat.completion");
        assertThat(answer.response().created()).isPositive();
    }

    @Test
    void aStreamThatDidNotComeFromTheRouterIsAnAnswerWithoutARoute() {
        Completion answer = completionOf(Source.of(text("Hi"), last("stop")).notRouted());

        assertThat(answer.servedByProvider()).isNull();
        assertThat(answer.servedModel()).isNull();
        assertThat(answer.failoverChain()).isEmpty();
        assertThat(answer.response().usage()).isEqualTo(USAGE);
    }

    @Test
    void aToolCallSplitAcrossChunksIsWhole() {
        Completion answer = completionOf(Source.of(
                tools(new ToolCallDelta(0, "call_1", "lookup_order", "")),
                tools(new ToolCallDelta(0, null, null, "{\"id\"")),
                tools(new ToolCallDelta(0, null, null, null)),
                tools(new ToolCallDelta(0, "", "", ":42}")),
                last("tool_calls")));

        assertThat(answer.message().toolCalls()).containsExactly(new ToolCall("call_1", "function", "lookup_order", "{\"id\":42}"));
        assertThat(answer.message().content()).isEmpty();
        assertThat(answer.response().choices().getFirst().finishReason()).isEqualTo("tool_calls");
    }

    @Test
    void severalToolCallsStayApartWhenTheirFragmentsAreMixed() {
        Completion answer = completionOf(Source.of(
                text("Checking. "),
                tools(new ToolCallDelta(1, "call_b", "list_orders", "{\"page\"")),
                tools(new ToolCallDelta(0, "call_a", "lookup_order", "{\"id\""), new ToolCallDelta(1, null, null, ":1}")),
                tools(new ToolCallDelta(0, null, null, ":42}")),
                last("tool_calls")));

        assertThat(answer.message()).isEqualTo(ChatMessage.assistant("Checking. ", List.of(
                new ToolCall("call_a", "function", "lookup_order", "{\"id\":42}"),
                new ToolCall("call_b", "function", "list_orders", "{\"page\":1}"))));
    }

    @Test
    void aToolCallWithoutArgumentsHasAnEmptyObject() {
        Completion answer = completionOf(Source.of(tools(new ToolCallDelta(0, "call_1", "ping", "")), last("tool_calls")));

        assertThat(answer.message().toolCalls()).extracting(ToolCall::argumentsJson).containsExactly("{}");
    }

    @Test
    void aToolCallThatNeverSaysWhichToolIsAnErrorAndNotACall() {
        ProviderError error = errorOf(Source.of(tools(new ToolCallDelta(0, "call_1", null, "{}")), last("tool_calls")));

        assertThat(error.errorCode()).isEqualTo("provider_invalid_response");
        assertThat(error.httpStatus()).isEqualTo(502);
        assertThat(error.upstreamAttempts()).isEqualTo(3);
    }

    @Test
    void aStreamThatEndsWithoutAFinishReasonGetsTheOneItsContentImplies() {
        assertThat(completionOf(Source.of(text("Hi"))).response().choices().getFirst().finishReason()).isEqualTo("stop");
        assertThat(completionOf(Source.of(tools(new ToolCallDelta(0, "call_1", "ping", "{}")))).response().choices().getFirst().finishReason())
                .isEqualTo("tool_calls");
    }

    @Test
    void usageThatWasNotReportedIsZeroAsItIsWithoutStreaming() {
        Source silent = new Source(List.of(text("Hi")), Flow.Subscriber::onComplete, false, Optional.empty());

        assertThat(completionOf(silent).response().usage()).isEqualTo(new Usage(0, 0, 0));
    }

    @Test
    void reasoningIsPutBackTogetherSoItCanBeSentBackWithTheAnswer() {
        Completion answer = completionOf(Source.of(
                StreamChunk.thinking("c1", 0, ThinkingBlock.thinking("Let me ", null)),
                StreamChunk.thinking("c1", 1, ThinkingBlock.thinking("see.", null)),
                StreamChunk.thinking("c1", 2, ThinkingBlock.thinking(null, "sig-1")),
                StreamChunk.thinking("c1", 3, ThinkingBlock.redacted("opaque")),
                StreamChunk.thinking("c1", 4, ThinkingBlock.thinking("More.", null)),
                text("Done"), last("stop")));

        assertThat(answer.message().thinkingBlocks()).containsExactly(
                ThinkingBlock.thinking("Let me see.", "sig-1"), ThinkingBlock.redacted("opaque"), ThinkingBlock.thinking("More.", null));
    }

    @Test
    void aFailureAfterPartOfTheTextIsAnErrorAndTheTextHadAlreadyArrived() {
        StringBuilder shown = new StringBuilder();
        Source broken = Source.of(text("On its "), tools(new ToolCallDelta(0, "call_1", "refund", "{\"id\"")))
                .endingWith(subscriber -> subscriber.onError(new ProviderStreamException(502, "provider_connection_lost", "gone", true)));

        ProviderResponse response = StreamCollector.onText(shown::append).collect(broken);

        assertThat(shown).hasToString("On its ");
        assertThat(response).isEqualTo(new ProviderError("provider_connection_lost", "gone", 502, true, 2, List.of("backup", "primary"), 3));
    }

    @Test
    void aFailureThatIsNotTheProvidersIsThrownAsItIs() {
        AssertionError unscripted = new AssertionError("no rule matches");
        IllegalStateException bug = new IllegalStateException("bug");

        assertThatThrownBy(() -> errorOf(Source.of(text("Hi")).endingWith(subscriber -> subscriber.onError(unscripted)))).isSameAs(unscripted);
        assertThatThrownBy(() -> errorOf(Source.of().endingWith(subscriber -> subscriber.onError(bug)))).isSameAs(bug);
    }

    @Test
    void aListenerThatFailsStopsTheStreamAndItsFailureReachesTheCaller() {
        IllegalStateException clientGone = new IllegalStateException("client gone");
        Source source = Source.of(text("one"), text("two"), last("stop"));

        assertThatThrownBy(() -> StreamCollector.onText(piece -> {
            throw clientGone;
        }).collect(source)).isSameAs(clientGone);

        assertThat(source.isCancelled()).isTrue();
        assertThat(source.sent).hasValue(1);
    }

    @Test
    void collectingHandsTheTextOverOnTheCallingThread() {
        List<Thread> threads = new ArrayList<>();

        StreamCollector.onText(piece -> threads.add(Thread.currentThread()))
                .collect(Source.of(text("one"), text("two"), last("stop")).onItsOwnThread());

        assertThat(threads).containsExactly(Thread.currentThread(), Thread.currentThread());
    }

    @Test
    void theNextChunkIsAskedForOnlyWhenTheListenerIsDoneWithTheLast() {
        Source source = Source.of(text("one"), text("two"), text("three"), last("stop")).onItsOwnThread();
        List<Long> sentWhileListening = new ArrayList<>();

        StreamCollector.onText(piece -> sentWhileListening.add(source.sent.get())).collect(source);

        assertThat(sentWhileListening).containsExactly(1L, 2L, 3L);
        assertThat(source.mostAskedForAtOnce).hasValue(1);
    }

    @Test
    void aVeryLongStreamDoesNotDeepenTheStack() {
        StreamChunk[] chunks = IntStream.range(0, 100_000).mapToObj(i -> text("x")).toArray(StreamChunk[]::new);

        assertThat(completionOf(Source.of(chunks)).message().content()).hasSize(100_000);
    }

    @Test
    void aStreamThatOutlastsTheTimeAllowedIsCancelledAndIsAnError() {
        Source silent = Source.of(text("one")).endingWith(subscriber -> { });

        ProviderResponse response = StreamCollector.ignoringText().within(Duration.ofMillis(50)).collect(silent);

        assertThat(response).isInstanceOfSatisfying(ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("stream_timeout");
            assertThat(error.httpStatus()).isEqualTo(504);
            assertThat(error.message()).contains("PT0.05S");
        });
        assertThat(silent.isCancelled()).isTrue();
    }

    @Test
    void theTimeAllowedMustBePositive() {
        assertThatIllegalArgumentException().isThrownBy(() -> StreamCollector.ignoringText().within(Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> StreamCollector.ignoringText().within(null));
    }

    @Test
    void anInterruptedReaderCancelsTheStreamAndStaysInterrupted() {
        Source silent = Source.of(text("one")).endingWith(subscriber -> { });

        ProviderResponse response = StreamCollector.onText(piece -> Thread.currentThread().interrupt()).collect(silent);

        assertThat(Thread.interrupted()).isTrue();
        assertThat(response).isInstanceOfSatisfying(ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("request_cancelled");
            assertThat(error.httpStatus()).isEqualTo(499);
        });
        assertThat(silent.isCancelled()).isTrue();
    }

    @Test
    void withoutWaitingTheAnswerIsAFuture() {
        List<String> pieces = new CopyOnWriteArrayList<>();
        AtomicReference<String> thread = new AtomicReference<>();

        CompletableFuture<ProviderResponse> answer = StreamCollector.onText(piece -> {
            pieces.add(piece);
            thread.set(Thread.currentThread().getName());
        }).collectAsync(Source.of(text("On "), text("its way."), last("stop")).onItsOwnThread());

        assertThat(answer.join()).isInstanceOfSatisfying(Completion.class,
                completion -> assertThat(completion.message().content()).isEqualTo("On its way."));
        assertThat(pieces).containsExactly("On ", "its way.");
        assertThat(thread).hasValue("the-stream");
    }

    @Test
    void cancellingTheFutureCancelsTheStream() {
        Source silent = Source.of(text("one")).endingWith(subscriber -> { });
        CompletableFuture<ProviderResponse> answer = StreamCollector.ignoringText().collectAsync(silent);

        answer.cancel(true);

        assertThat(silent.isCancelled()).isTrue();
    }

    @Test
    void theTimeAllowedHoldsWithoutWaitingToo() {
        Source silent = Source.of(text("one")).endingWith(subscriber -> { });

        ProviderResponse response = StreamCollector.ignoringText().within(Duration.ofMillis(50)).collectAsync(silent).join();

        assertThat(response).isInstanceOfSatisfying(ProviderError.class, error -> assertThat(error.errorCode()).isEqualTo("stream_timeout"));
        assertThat(silent.isCancelled()).isTrue();
    }

    @Test
    void failuresThatAreNotTheProvidersFailTheFuture() {
        IllegalStateException clientGone = new IllegalStateException("client gone");
        Source source = Source.of(text("one"), last("stop"));

        CompletableFuture<ProviderResponse> answer = StreamCollector.onText(piece -> {
            throw clientGone;
        }).collectAsync(source);

        assertThatThrownBy(answer::join).isInstanceOf(CompletionException.class).hasCause(clientGone);
        assertThat(source.isCancelled()).isTrue();
    }

    @Test
    void oneCollectorReadsSeveralStreams() {
        StreamCollector collector = StreamCollector.ignoringText();

        assertThat(((Completion) collector.collect(Source.of(text("one")))).message().content()).isEqualTo("one");
        assertThat(((Completion) collector.collect(Source.of(text("two")))).message().content()).isEqualTo("two");
    }
}
