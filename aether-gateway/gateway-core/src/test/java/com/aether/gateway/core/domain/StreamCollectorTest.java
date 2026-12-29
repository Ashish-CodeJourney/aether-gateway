package com.aether.gateway.core.domain;

import com.aether.gateway.core.domain.ProviderResponse.Completion;
import com.aether.gateway.core.domain.ProviderResponse.ProviderError;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;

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

        Source again() {
            return new Source(chunks, ending, threaded, attribution);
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
    void aStreamThatStopsWithoutSayingItIsCompleteIsAnErrorAndNeverAnAnswer() {
        List<Source> cutShort = List.of(
                Source.of(),
                Source.of(text("Hi")),
                Source.of(tools(new ToolCallDelta(0, "call_1", "refund", ""))),
                Source.of(tools(new ToolCallDelta(0, "call_1", "refund", "{\"id\":4"))),
                Source.of(text("Hi"), tools(new ToolCallDelta(0, "call_1", "refund", "{\"id\":42}"))));

        assertThat(cutShort).allSatisfy(source -> assertThat(errorOf(source)).isEqualTo(
                new ProviderError("provider_connection_lost", "The provider's stream ended before the answer was complete", 502, true, 2,
                        List.of("backup", "primary"), 3).withUsage(SERVED.usage()).withEndedBy(SERVED.endedBy())));
        assertThat(((ProviderError) StreamCollector.ignoringText().collectAsync(Source.of(text("Hi"))).join()).errorCode())
                .isEqualTo("provider_connection_lost");
    }

    @Test
    void theListenerKeepsTheTextOfAStreamThatWasCutShort() {
        StringBuilder shown = new StringBuilder();

        ProviderResponse response = StreamCollector.onText(shown::append).collect(Source.of(text("On its ")));

        assertThat(shown).hasToString("On its ");
        assertThat(response).isInstanceOf(ProviderError.class);
    }

    @Test
    void aLastChunkWithoutAReasonGetsTheOneItsContentImplies() {
        assertThat(completionOf(Source.of(text("Hi"), last(null))).response().choices().getFirst().finishReason()).isEqualTo("stop");
        assertThat(completionOf(Source.of(tools(new ToolCallDelta(0, "call_1", "ping", "{}")), last(null))).response().choices().getFirst()
                .finishReason()).isEqualTo("tool_calls");
    }

    @Test
    void aToolCallWhoseArgumentsAreNotCompleteJsonIsAnErrorAndNotACall() {
        ProviderError garbled = errorOf(Source.of(tools(new ToolCallDelta(0, "call_1", "refund", "{\"id\":4")), last("tool_calls")));
        ProviderError outOfTokens = errorOf(Source.of(tools(new ToolCallDelta(0, "call_1", "refund", "{\"id\":4")), last("length")));

        assertThat(garbled.errorCode()).isEqualTo("provider_invalid_response");
        assertThat(garbled.httpStatus()).isEqualTo(502);
        assertThat(garbled.retryable()).isTrue();
        assertThat(garbled.message()).isEqualTo("The arguments of the call to tool 'refund' are not complete JSON");
        assertThat(outOfTokens.message()).isEqualTo(
                "The arguments of the call to tool 'refund' are not complete JSON: the answer reached its token limit");
        assertThat(outOfTokens.retryable()).isFalse();
    }

    @Test
    void anErrorForAToolCallThatCannotBeRunSaysWhatItUsed() {
        assertThat(errorOf(Source.of(tools(new ToolCallDelta(0, "call_1", "refund", "{\"id\":4")), last("length"))).usage()).contains(USAGE);
        assertThat(errorOf(Source.of(tools(new ToolCallDelta(0, "call_1", null, "{}")), last("tool_calls"))).usage()).contains(USAGE);
        assertThat(errorOf(Source.of(tools(new ToolCallDelta(0, "call_1", "refund", "{\"id\":4")),
                new StreamChunk("c1", 0, "", true)).notRouted()).usage()).isEmpty();
    }

    @Test
    void parallelCallsThatAProviderDoesNotNumberStayApart() {
        Completion answer = completionOf(Source.of(
                tools(new ToolCallDelta(0, "c_a", "lookup_order", "{\"id\":42}")),
                tools(new ToolCallDelta(0, "c_b", "list_orders", "{\"pa")),
                tools(new ToolCallDelta(0, null, null, "ge\":1}")),
                last("tool_calls")));

        assertThat(answer.message().toolCalls()).containsExactly(
                new ToolCall("c_a", "function", "lookup_order", "{\"id\":42}"), new ToolCall("c_b", "function", "list_orders", "{\"page\":1}"));
    }

    @Test
    void aCallWhoseIdChangesWithEveryFragmentIsOneCallUnderItsFirstId() {
        Completion answer = completionOf(Source.of(
                tools(new ToolCallDelta(0, "r1", "lookup_order", "")),
                tools(new ToolCallDelta(0, "r2", null, "{\"id\":")),
                tools(new ToolCallDelta(0, "r3", null, "42}")),
                last("tool_calls")));

        assertThat(answer.message().toolCalls()).containsExactly(new ToolCall("r1", "function", "lookup_order", "{\"id\":42}"));
    }

    /**
     * A part of an error or an answer that is added later has to be
     * carried here too, or reading a stream would lose it. Two failures,
     * because only refused credentials have a provider code and they never
     * have a wait.
     */
    @Test
    void everyPartOfAnErrorIsCarried() throws Exception {
        ProviderError limited = errorOf(failing(new ProviderStreamException(
                429, "rate_limited", "slow down", true, Optional.of(Duration.ofSeconds(77)), Optional.of(USAGE), Optional.empty())));
        ProviderError refused = errorOf(failing(new ProviderStreamException(
                401, "provider_auth_failed", "refused", true, Optional.empty(), Optional.empty(), Optional.of("invalid_api_key"))));

        assertEveryPartIsSet(ProviderError.class, List.of(limited, refused), new ProviderError("another_code", "another message", 500, false), Set.of());
        assertThat(limited.retryAfter()).contains(Duration.ofSeconds(77));
        assertThat(limited.usage()).contains(USAGE);
        assertThat(limited.endedBy()).contains(new EndedBy("primary", "gpt-5-mini"));
        assertThat(refused.providerCode()).contains("invalid_api_key");
    }

    private static Source failing(Throwable failure) {
        return Source.of().endingWith(subscriber -> subscriber.onError(failure));
    }

    @Test
    void everyPartOfAnAnswerIsCarried() throws Exception {
        assertEveryPartIsSet(Completion.class, List.of(completionOf(Source.of(text("Hi"), last("stop")))),
                new Completion(new ChatCompletionResponse("other", "chat.completion", 1, "m", List.of(), USAGE)), Set.of("cacheHit"));

        StreamAttribution cached = StreamAttribution.fromCache(USAGE);
        assertThat(completionOf(new Source(List.of(text("Hi"), last("stop")), Flow.Subscriber::onComplete, false, Optional.of(cached))).cacheHit())
                .isTrue();
    }

    private static <R extends Record> void assertEveryPartIsSet(Class<R> type, List<R> carried, R bare, Set<String> checkedElsewhere) throws Exception {
        for (var part : type.getRecordComponents()) {
            if (!checkedElsewhere.contains(part.getName())) {
                Object unset = part.getAccessor().invoke(bare);
                List<Object> values = new ArrayList<>();
                for (R one : carried) {
                    values.add(part.getAccessor().invoke(one));
                }
                assertThat(values)
                        .as("the collector must carry %s.%s; set it in this test's stream", type.getSimpleName(), part.getName())
                        .anySatisfy(value -> assertThat(value).isNotEqualTo(unset));
            }
        }
    }

    @Test
    void aStreamThatWasReadToItsEndIsNoTimeoutHoweverSlowTheListener() {
        StreamCollector slow = StreamCollector.onText(piece -> pause(Duration.ofMillis(300))).within(Duration.ofMillis(100));
        StreamChunk wholeAnswer = new StreamChunk("c1", 0, "Hi", true, List.of(), "stop", USAGE);

        assertThat(slow.collect(Source.of(wholeAnswer))).isInstanceOf(Completion.class);
        assertThat(slow.collect(Source.of(wholeAnswer).onItsOwnThread())).isInstanceOf(Completion.class);
        assertThat(slow.collectAsync(Source.of(wholeAnswer).onItsOwnThread()).join()).isInstanceOf(Completion.class);
    }

    @Test
    void aProviderThatSaysTheLastWordButDoesNotHangUpHasAnswered() {
        StreamCollector limited = StreamCollector.ignoringText().within(Duration.ofMillis(100));
        Source stillOpen = Source.of(text("Hi"), last("stop")).endingWith(subscriber -> { });
        Source stillOpenToo = Source.of(text("Hi"), last("stop")).endingWith(subscriber -> { });

        assertThat(limited.collect(stillOpen)).isInstanceOf(Completion.class);
        assertThat(limited.collectAsync(stillOpenToo).join()).isInstanceOf(Completion.class);
        assertThat(stillOpen.isCancelled()).isTrue();
        assertThat(stillOpenToo.isCancelled()).isTrue();
    }

    private static final List<StreamCollector> WITH_AND_WITHOUT_A_LIMIT = List.of(
            StreamCollector.ignoringText(), StreamCollector.ignoringText().within(Duration.ofSeconds(10)));

    /** Unlike join, it ends when the answer never comes. */
    private static ProviderResponse inTime(CompletableFuture<ProviderResponse> answer) {
        return answer.orTimeout(10, TimeUnit.SECONDS).join();
    }

    /** What becomes of {@code source}, read by every kind of collector, waiting and not waiting. */
    private static List<ProviderResponse> readInEveryWay(Supplier<Source> source) {
        return WITH_AND_WITHOUT_A_LIMIT.stream()
                .flatMap(collector -> Stream.of(source.get(), source.get().onItsOwnThread())
                        .flatMap(stream -> Stream.of(collector.collect(stream), inTime(collector.collectAsync(stream.again())))))
                .toList();
    }

    private static void assertTheAnswerIs(String text, Supplier<Source> source) {
        assertThat(readInEveryWay(source)).hasSize(8).allSatisfy(response -> assertThat(response).isInstanceOfSatisfying(Completion.class, answer -> {
            assertThat(answer.message().content()).isEqualTo(text);
            assertThat(answer.response().choices().getFirst().finishReason()).isEqualTo("stop");
            assertThat(answer.response().usage()).isEqualTo(USAGE);
        }));
    }

    @Test
    void theAnswerIsReturnedWithItsLastChunkAndTheStreamCancelledWhetherOrNotTheProviderHangsUp() {
        assertTheAnswerIs("Hi", () -> Source.of(text("Hi"), last("stop")).endingWith(subscriber -> { }));

        Source waited = Source.of(text("Hi"), last("stop")).endingWith(subscriber -> { });
        Source notWaited = Source.of(text("Hi"), last("stop")).endingWith(subscriber -> { });
        StreamCollector.ignoringText().collect(waited);
        inTime(StreamCollector.ignoringText().collectAsync(notWaited));
        assertThat(List.of(waited, notWaited)).allSatisfy(source -> assertThat(source.isCancelled()).isTrue());
    }

    @Test
    void aFailureAfterTheLastChunkDoesNotTakeTheAnswerAway() {
        List.of(new ProviderStreamException(502, "provider_connection_lost", "reset", true), new IllegalStateException("closed twice")).forEach(late ->
                assertTheAnswerIs("Hi", () -> Source.of(text("Hi"), last("stop")).endingWith(subscriber -> subscriber.onError(late))));
    }

    @Test
    void whatAProviderSendsAfterItsLastChunkIsNotPartOfTheAnswer() {
        StringBuilder shown = new StringBuilder();
        StreamChunk[] goingOn = Stream.concat(Stream.of(text("Hi"), last("stop")), Stream.generate(() -> text("!")).limit(1_000)).toArray(StreamChunk[]::new);

        assertTheAnswerIs("Hi", () -> Source.of(goingOn));
        StreamCollector.onText(shown::append).collect(Source.of(goingOn));
        assertThat(shown).hasToString("Hi");
    }

    /** Whoever waits for the future may look at what was recorded about the call right away. */
    @Test
    void theStreamIsCancelledBeforeTheFutureIsCompleted() {
        AtomicReference<CompletableFuture<ProviderResponse>> answer = new AtomicReference<>();
        AtomicBoolean doneWhenCancelled = new AtomicBoolean(true);
        Flow.Publisher<StreamChunk> onAsking = subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
            @Override
            public void request(long count) {
                Thread.ofVirtual().start(() -> {
                    while (answer.get() == null) {
                        Thread.onSpinWait();
                    }
                    subscriber.onNext(last("stop"));
                });
            }

            @Override
            public void cancel() {
                doneWhenCancelled.compareAndSet(true, answer.get().isDone());
            }
        });

        answer.set(StreamCollector.ignoringText().collectAsync(onAsking));

        assertThat(inTime(answer.get())).isInstanceOf(Completion.class);
        assertThat(doneWhenCancelled).isFalse();
    }

    private static final StreamChunk FINISHED_BUT_NOT_LAST = new StreamChunk("c1", 0, "Hi", false, List.of(), "stop");

    @Test
    void theUsageThatFollowsAFinishReasonIsStillCollected() {
        assertTheAnswerIs("Hi", () -> Source.of(FINISHED_BUT_NOT_LAST, last(null)).endingWith(subscriber -> { }));
        assertTheAnswerIs("Hi", () -> Source.of(FINISHED_BUT_NOT_LAST, new StreamChunk("c1", 0, "", false, List.of(), null, USAGE)));
    }

    @Test
    void anAnswerWithAFinishReasonIsNotLostWhenItsStreamBreaksOrOutlastsTheTimeAllowed() {
        StreamCollector limited = StreamCollector.ignoringText().within(Duration.ofMillis(100));
        Supplier<Source> broken = () -> Source.of(FINISHED_BUT_NOT_LAST).endingWith(
                subscriber -> subscriber.onError(new ProviderStreamException(502, "provider_connection_lost", "reset", true)));
        Supplier<Source> open = () -> Source.of(FINISHED_BUT_NOT_LAST).endingWith(subscriber -> { });
        Supplier<Source> goingOn = () -> new Source(Collections.nCopies(1_000_000, FINISHED_BUT_NOT_LAST), subscriber -> { }, true, Optional.empty());

        assertTheAnswerIs("Hi", broken);
        assertThat(List.of(limited.collect(open.get()), inTime(limited.collectAsync(open.get())),
                limited.collect(goingOn.get()), inTime(limited.collectAsync(goingOn.get()))))
                .allSatisfy(response -> assertThat(response).isInstanceOf(Completion.class));
    }

    @Test
    void aFailureThatIsNotTheProvidersIsStillThrownAfterAFinishReason() {
        IllegalStateException bug = new IllegalStateException("bug");

        assertThatThrownBy(() -> completionOf(Source.of(FINISHED_BUT_NOT_LAST).endingWith(subscriber -> subscriber.onError(bug)))).isSameAs(bug);
    }

    @Test
    void aSlowListenerBeforeTheEndOfTheStreamStillCountsAgainstTheTimeAllowed() {
        StreamCollector slow = StreamCollector.onText(piece -> pause(Duration.ofMillis(300))).within(Duration.ofMillis(100));

        assertThat(slow.collect(Source.of(text("one"), last("stop")))).isInstanceOfSatisfying(ProviderError.class,
                error -> assertThat(error.errorCode()).isEqualTo("stream_timeout"));
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void usageThatWasNotReportedIsZeroAsItIsWithoutStreaming() {
        Source silent = new Source(List.of(new StreamChunk("c1", 0, "Hi", true)), Flow.Subscriber::onComplete, false, Optional.empty());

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
        assertThat(response).isEqualTo(new ProviderError("provider_connection_lost", "gone", 502, true, 2, List.of("backup", "primary"), 3)
                .withUsage(SERVED.usage()).withEndedBy(Optional.of(new EndedBy("primary", "gpt-5-mini"))));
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
        StreamChunk[] chunks = IntStream.rangeClosed(1, 100_000).mapToObj(i -> new StreamChunk("c1", i, "x", i == 100_000)).toArray(StreamChunk[]::new);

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

    /** A stream that knows which providers were tried only once it is given up, and whose connection answers a cancel with a failure. */
    private static final class SettledWhenCancelled implements AttributedStream {
        private final AtomicReference<StreamAttribution> attribution = new AtomicReference<>();

        @Override
        public Optional<StreamAttribution> attribution() {
            return Optional.ofNullable(attribution.get());
        }

        @Override
        public void subscribe(Flow.Subscriber<? super StreamChunk> subscriber) {
            subscriber.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long count) {
                }

                @Override
                public void cancel() {
                    attribution.set(SERVED);
                    subscriber.onError(new ProviderStreamException(502, "provider_invalid_response", "the call was cancelled", true));
                }
            });
        }
    }

    @Test
    void aStreamThatIsGivenUpSaysWhichProvidersWereTriedUntilThen() {
        StreamCollector limited = StreamCollector.ignoringText().within(Duration.ofMillis(50));
        ProviderResponse waited = limited.collect(new SettledWhenCancelled());
        ProviderResponse notWaited = inTime(limited.collectAsync(new SettledWhenCancelled()));
        Thread.currentThread().interrupt();
        ProviderResponse interrupted = StreamCollector.ignoringText().collect(new SettledWhenCancelled());

        assertThat(Thread.interrupted()).isTrue();
        assertThat(List.of(waited, notWaited, interrupted)).extracting(response -> ((ProviderError) response).errorCode())
                .containsExactly("stream_timeout", "stream_timeout", "request_cancelled");
        assertThat(List.of(waited, notWaited, interrupted)).allSatisfy(response ->
                assertThat(response).isInstanceOfSatisfying(ProviderError.class, error -> {
                    assertThat(error.upstreamAttempts()).isEqualTo(3);
                    assertThat(error.failoverChain()).containsExactly("backup", "primary");
                    assertThat(error.endedBy()).isEqualTo(SERVED.endedBy());
                }));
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

        assertThat(((Completion) collector.collect(Source.of(new StreamChunk("c1", 0, "one", true)))).message().content()).isEqualTo("one");
        assertThat(((Completion) collector.collect(Source.of(new StreamChunk("c1", 0, "two", true)))).message().content()).isEqualTo("two");
    }
}
