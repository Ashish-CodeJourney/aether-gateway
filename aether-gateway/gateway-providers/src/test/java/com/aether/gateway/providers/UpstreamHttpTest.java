package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import org.junit.jupiter.api.Test;
import org.reactivestreams.Subscription;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.Disposable;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Hooks;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What happens to the connection when the gateway gives up
 * on a silent provider. A limit that only stopped waiting would leave the
 * socket open, and a provider that hangs would pile connections up; these
 * tests watch the provider's side of each connection.
 */
class UpstreamHttpTest {

    private static final String FIRST_CHUNK = """
            data: {"id":"c1","object":"chat.completion.chunk","created":1,"model":"m","choices":[{"index":0,"delta":{"content":"Hello"},"finish_reason":null}]}

            """;

    private static UpstreamTimeouts with(UpstreamLimit limit, Duration value) {
        return UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.of(Map.of(limit, value)));
    }

    private static OpenAiCompatibleAdapter adapter(StallingProvider provider, UpstreamTimeouts timeouts) {
        UpstreamHttp http = UpstreamHttp.of(timeouts);
        return new OpenAiCompatibleAdapter("p", provider.baseUrl(), "sk-test", http.rest(), http.web());
    }

    private static ChatCompletionRequest request(boolean stream) {
        return new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), stream);
    }

    private static void awaitConnections(StallingProvider provider, int connections) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (provider.connectionsAccepted() < connections && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        Thread.sleep(100);
    }

    private static void awaitClosedByTheCaller(StallingProvider provider, int connections) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (provider.connectionsClosedByTheCaller() < connections && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(provider.connectionsClosedByTheCaller()).as("connections the gateway closed").isEqualTo(connections);
    }

    /** For calls that race with their limit: one cut before it connected never reaches the provider, so only the connections it saw count. */
    private static void awaitEveryAcceptedConnectionClosedByTheCaller(StallingProvider provider) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (provider.connectionsClosedByTheCaller() < provider.connectionsAccepted() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(provider.connectionsAccepted()).as("connections the provider accepted").isPositive();
        assertThat(provider.connectionsClosedByTheCaller()).as("connections the gateway closed").isEqualTo(provider.connectionsAccepted());
    }

    @Test
    void aCallCutAtTheResponseLimitClosesItsConnection() throws InterruptedException {
        try (StallingProvider silent = StallingProvider.thatNeverAnswers()) {
            ProviderResponse response = adapter(silent, with(UpstreamLimit.RESPONSE, Duration.ofMillis(200))).invoke(request(false));

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                    error -> assertThat(error.errorCode()).isEqualTo("provider_timeout"));
            awaitClosedByTheCaller(silent, 1);
        }
    }

    @Test
    void aCallCutWhileItsBodyWasStalledClosesItsConnection() throws InterruptedException {
        try (StallingProvider stalled = StallingProvider.thatStallsAfterTheHeaders("application/json")) {
            ProviderResponse response = adapter(stalled, with(UpstreamLimit.RESPONSE, Duration.ofMillis(200))).invoke(request(false));

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                    error -> assertThat(error.errorCode()).isEqualTo("provider_timeout"));
            awaitClosedByTheCaller(stalled, 1);
        }
    }

    @Test
    void aStreamCutBeforeItsResponseStartedClosesItsConnection() throws InterruptedException {
        try (StallingProvider silent = StallingProvider.thatNeverAnswers()) {
            Throwable failure = org.assertj.core.api.Assertions.catchThrowable(() -> JdkFlowAdapter
                    .flowPublisherToFlux(adapter(silent, with(UpstreamLimit.FIRST_CHUNK, Duration.ofMillis(200))).invokeStreaming(request(true)))
                    .blockLast(Duration.ofSeconds(10)));

            assertThat(failure).hasMessageContaining("did not answer in time");
            awaitClosedByTheCaller(silent, 1);
        }
    }

    @Test
    void aStreamCutBeforeItsFirstChunkClosesItsConnection() throws InterruptedException {
        try (StallingProvider stalled = StallingProvider.thatStallsBeforeTheFirstChunk("text/event-stream")) {
            Throwable failure = org.assertj.core.api.Assertions.catchThrowable(() -> JdkFlowAdapter
                    .flowPublisherToFlux(adapter(stalled, with(UpstreamLimit.FIRST_CHUNK, Duration.ofMillis(200))).invokeStreaming(request(true)))
                    .blockLast(Duration.ofSeconds(10)));

            assertThat(failure).hasMessageContaining("did not answer in time");
            awaitClosedByTheCaller(stalled, 1);
        }
    }

    @Test
    void aStreamCutAtTheIdleLimitClosesItsConnection() throws InterruptedException {
        try (StallingProvider stalled = StallingProvider.thatStallsAfter("text/event-stream", FIRST_CHUNK.getBytes(StandardCharsets.UTF_8))) {
            List<ProviderResponse.StreamChunk> chunks = new CopyOnWriteArrayList<>();

            Throwable failure = org.assertj.core.api.Assertions.catchThrowable(() -> JdkFlowAdapter
                    .flowPublisherToFlux(adapter(stalled, with(UpstreamLimit.STREAM_IDLE, Duration.ofMillis(200))).invokeStreaming(request(true)))
                    .doOnNext(chunks::add)
                    .blockLast(Duration.ofSeconds(10)));

            assertThat(chunks).hasSize(1);
            assertThat(failure).hasMessageContaining("did not answer in time");
            awaitClosedByTheCaller(stalled, 1);
        }
    }

    @Test
    void aStreamTheSubscriberCancelsClosesItsConnection() throws InterruptedException {
        try (StallingProvider stalled = StallingProvider.thatStallsAfter("text/event-stream", FIRST_CHUNK.getBytes(StandardCharsets.UTF_8))) {
            List<ProviderResponse.StreamChunk> chunks = new CopyOnWriteArrayList<>();
            Disposable subscription = JdkFlowAdapter
                    .flowPublisherToFlux(adapter(stalled, UpstreamTimeouts.DEFAULTS).invokeStreaming(request(true)))
                    .subscribe(chunks::add, ignored -> { });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (chunks.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }

            subscription.dispose();

            assertThat(chunks).hasSize(1);
            awaitClosedByTheCaller(stalled, 1);
        }
    }

    /**
     * Cancelling a call makes the HTTP client fail it with "request
     * cancelled". Nobody is left to hear that failure, and Reactor logs a
     * failure nobody hears as an error with a stack trace: one per
     * timed-out stream and per client that went away, were it passed on.
     */
    @Test
    void aStreamCutBeforeItsResponseStartedLeavesNoFailureBehindForReactorToLog() throws InterruptedException {
        List<Throwable> dropped = new CopyOnWriteArrayList<>();
        Hooks.onErrorDropped(dropped::add);
        try (StallingProvider silent = StallingProvider.thatNeverAnswers()) {
            org.assertj.core.api.Assertions.catchThrowable(() -> JdkFlowAdapter
                    .flowPublisherToFlux(adapter(silent, with(UpstreamLimit.FIRST_CHUNK, Duration.ofMillis(200))).invokeStreaming(request(true)))
                    .blockLast(Duration.ofSeconds(10)));
            awaitClosedByTheCaller(silent, 1);
            Thread.sleep(300);

            assertThat(dropped).isEmpty();
        } finally {
            Hooks.resetOnErrorDropped();
        }
    }

    @Test
    void aStreamTheSubscriberCancelsBeforeItsResponseStartedClosesItsConnectionAndLeavesNoFailureBehind() throws InterruptedException {
        List<Throwable> dropped = new CopyOnWriteArrayList<>();
        Hooks.onErrorDropped(dropped::add);
        try (StallingProvider silent = StallingProvider.thatNeverAnswers()) {
            Disposable subscription = JdkFlowAdapter
                    .flowPublisherToFlux(adapter(silent, UpstreamTimeouts.DEFAULTS).invokeStreaming(request(true)))
                    .subscribe(ignored -> { }, ignored -> { });
            awaitConnections(silent, 1);

            subscription.dispose();

            awaitClosedByTheCaller(silent, 1);
            Thread.sleep(300);
            assertThat(dropped).isEmpty();
        } finally {
            Hooks.resetOnErrorDropped();
        }
    }

    @Test
    void interruptingABlockedCallClosesItsConnectionLongBeforeItsLimit() throws Exception {
        try (StallingProvider silent = StallingProvider.thatNeverAnswers();
             ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            OpenAiCompatibleAdapter adapter = adapter(silent, UpstreamTimeouts.DEFAULTS);
            Future<ProviderResponse> call = threads.submit(() -> adapter.invoke(request(false)));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (silent.connectionsAccepted() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }

            call.cancel(true);

            awaitClosedByTheCaller(silent, 1);
        }
    }

    @Test
    void manyCallsToAHungProviderLeaveNoConnectionOpenOnceTheyHaveTimedOut() throws Exception {
        int hungCalls = 20;
        try (StallingProvider silent = StallingProvider.thatNeverAnswers();
             ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor()) {
            OpenAiCompatibleAdapter adapter = adapter(silent, with(UpstreamLimit.RESPONSE, Duration.ofMillis(300)));

            List<Future<ProviderResponse>> calls = IntStream.range(0, hungCalls)
                    .mapToObj(call -> threads.submit(() -> adapter.invoke(request(false))))
                    .toList();

            for (Future<ProviderResponse> call : calls) {
                assertThat(call.get(10, TimeUnit.SECONDS)).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                        error -> assertThat(error.errorCode()).isEqualTo("provider_timeout"));
            }
            assertThat(silent.connectionsAccepted()).isEqualTo(hungCalls);
            awaitClosedByTheCaller(silent, hungCalls);
        }
    }

    @Test
    void adaptersWithTheSameConnectLimitShareOneHttpClientSoRebuildingThemAddsNoThreads() {
        UpstreamHttp one = UpstreamHttp.of(with(UpstreamLimit.RESPONSE, Duration.ofSeconds(30)));
        UpstreamHttp another = UpstreamHttp.of(with(UpstreamLimit.STREAM_IDLE, Duration.ofSeconds(10)));
        UpstreamHttp slowToConnect = UpstreamHttp.of(with(UpstreamLimit.CONNECT, Duration.ofSeconds(9)));

        assertThat(one.client()).isSameAs(another.client());
        assertThat(slowToConnect.client()).isNotSameAs(one.client());
        assertThat(one.client().connectTimeout()).contains(Duration.ofSeconds(5));
        assertThat(slowToConnect.client().connectTimeout()).contains(Duration.ofSeconds(9));
    }

    private static Set<Thread> selectorThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("HttpClient-") && thread.getName().endsWith("-SelectorManager"))
                .collect(Collectors.toSet());
    }

    /** The JVM ends a client's thread within seconds of finding that nothing refers to the client. */
    private static boolean allEndOnceCollected(Set<Thread> threads) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (threads.stream().anyMatch(Thread::isAlive) && System.nanoTime() < deadline) {
            System.gc();
            Thread.sleep(100);
        }
        return threads.stream().noneMatch(Thread::isAlive);
    }

    /** What a routing reload leaves behind: adapters that were used and that nothing refers to any more. */
    private static void useAndDropAdaptersFor(StallingProvider silent, List<Duration> connectLimits) {
        connectLimits.forEach(connect -> adapter(silent, with(UpstreamLimit.RESPONSE, Duration.ofMillis(50))
                .with(TimeoutOverrides.of(Map.of(UpstreamLimit.CONNECT, connect)))).invoke(request(false)));
    }

    @Test
    void theClientsOfAdaptersNobodyUsesAnyMoreAreClosedAndTheOnesInUseAreNot() throws InterruptedException {
        try (StallingProvider silent = StallingProvider.thatNeverAnswers()) {
            UpstreamHttp stillInUse = UpstreamHttp.of(with(UpstreamLimit.CONNECT, Duration.ofMillis(7001)));
            Set<Thread> before = selectorThreads();

            useAndDropAdaptersFor(silent, List.of(Duration.ofMillis(7002), Duration.ofMillis(7003), Duration.ofMillis(7004)));

            Set<Thread> ofTheDroppedAdapters = new HashSet<>(selectorThreads());
            ofTheDroppedAdapters.removeAll(before);
            assertThat(ofTheDroppedAdapters).hasSize(3);
            assertThat(allEndOnceCollected(ofTheDroppedAdapters)).as("the threads of the clients nobody uses have ended").isTrue();
            assertThat(UpstreamHttp.of(with(UpstreamLimit.CONNECT, Duration.ofMillis(7001))).client()).isSameAs(stillInUse.client());
        }
    }

    @Test
    void aConnectLimitThatComesBackAfterItsClientWasClosedGetsAWorkingClient() throws InterruptedException {
        try (StallingProvider silent = StallingProvider.thatNeverAnswers()) {
            Set<Thread> before = selectorThreads();
            useAndDropAdaptersFor(silent, List.of(Duration.ofMillis(7005)));
            Set<Thread> first = new HashSet<>(selectorThreads());
            first.removeAll(before);
            assertThat(allEndOnceCollected(first)).isTrue();

            useAndDropAdaptersFor(silent, List.of(Duration.ofMillis(7005)));

            assertThat(silent.connectionsAccepted()).isEqualTo(2);
        }
    }

    private static Disposable aStreamWhoseAdapterIsDropped(StallingProvider provider, AtomicInteger chunks, AtomicReference<Throwable> failure) {
        return JdkFlowAdapter.flowPublisherToFlux(adapter(provider, with(UpstreamLimit.CONNECT, Duration.ofMillis(7006))).invokeStreaming(request(true)))
                .subscribe(chunk -> chunks.incrementAndGet(), failure::set);
    }

    @Test
    void aStreamThatOutlivesItsAdapterKeepsItsConnectionUntilItEnds() throws InterruptedException {
        try (StallingProvider stalled = StallingProvider.thatStallsAfter("text/event-stream", FIRST_CHUNK.getBytes(StandardCharsets.UTF_8))) {
            AtomicInteger chunks = new AtomicInteger();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Disposable stream = aStreamWhoseAdapterIsDropped(stalled, chunks, failure);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (chunks.get() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }

            for (int i = 0; i < 50; i++) {
                System.gc();
                Thread.sleep(100);
            }

            assertThat(failure).hasNullValue();
            assertThat(stalled.connectionsClosedByTheCaller()).as("connections closed while the stream was open").isZero();
            stream.dispose();
            awaitClosedByTheCaller(stalled, 1);
        }
    }

    @Test
    void noConnectionStaysOpenWhenAResponseStartsJustAsItsCallIsCut() throws InterruptedException {
        Duration limit = Duration.ofMillis(100);
        int calls = 600;
        try (StallingProvider racing = StallingProvider.thatOpensItsStreamAround("text/event-stream", limit, 4)) {
            WebClient client = UpstreamHttp.of(with(UpstreamLimit.FIRST_CHUNK, limit)).web().baseUrl(racing.baseUrl()).build();

            Flux.range(0, calls)
                    .flatMap(call -> client.post().uri("/v1/chat/completions").bodyValue("{}").retrieve().bodyToFlux(String.class)
                            .then().onErrorResume(failure -> Mono.empty()), 40)
                    .blockLast(Duration.ofMinutes(2));

            awaitEveryAcceptedConnectionClosedByTheCaller(racing);
        }
    }

    /**
     * {@code take(Duration)} cancels the call before it completes, so now
     * and then the reader is told of the cancellation first. That one
     * signal is expected here; any other failure fails the test.
     */
    @Test
    void noConnectionStaysOpenWhenAResponseStartsJustAsItsCallerGoesAway() throws InterruptedException {
        Duration goesAwayAfter = Duration.ofMillis(100);
        int calls = 600;
        try (StallingProvider racing = StallingProvider.thatOpensItsStreamAround("text/event-stream", goesAwayAfter, 4)) {
            WebClient client = UpstreamHttp.of(UpstreamTimeouts.DEFAULTS).web().baseUrl(racing.baseUrl()).build();

            Flux.range(0, calls)
                    .flatMap(call -> client.post().uri("/v1/chat/completions").bodyValue("{}").retrieve().bodyToFlux(String.class)
                            .take(goesAwayAfter).then()
                            .onErrorResume(CancellableJdkConnectorTest::isWhatALateReaderIsTold, late -> Mono.empty()), 40)
                    .blockLast(Duration.ofMinutes(2));

            awaitEveryAcceptedConnectionClosedByTheCaller(racing);
        }
    }

    /** Reads a body only as far as the test asks it to. */
    private static final class SlowReader extends BaseSubscriber<DataBuffer> {
        private final AtomicLong bytes = new AtomicLong();
        private final AtomicReference<Throwable> error = new AtomicReference<>();
        private final AtomicBoolean completed = new AtomicBoolean();

        @Override
        protected void hookOnSubscribe(Subscription subscription) {
            // nothing is asked for until the test asks
        }

        @Override
        protected void hookOnNext(DataBuffer buffer) {
            bytes.addAndGet(buffer.readableByteCount());
            DataBufferUtils.release(buffer);
        }

        @Override
        protected void hookOnError(Throwable failure) {
            error.set(failure);
        }

        @Override
        protected void hookOnComplete() {
            completed.set(true);
        }
    }

    @Test
    void aReaderThatStopsReadingAStreamIsNotAProviderGoingSilent() throws InterruptedException {
        Duration idle = Duration.ofMillis(200);
        int chunks = 200;
        int chunkSize = 4096;
        try (StallingProvider provider = StallingProvider.thatStreams("text/event-stream", chunks, chunkSize)) {
            WebClient client = UpstreamHttp.of(with(UpstreamLimit.STREAM_IDLE, idle)).web().baseUrl(provider.baseUrl()).build();
            SlowReader reader = new SlowReader();
            client.post().uri("/v1/chat/completions").bodyValue("{}").retrieve().bodyToFlux(DataBuffer.class).subscribe(reader);

            reader.request(1);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (reader.bytes.get() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            Thread.sleep(idle.multipliedBy(3));

            assertThat(reader.error.get()).as("a reader that has stopped reading is not a timeout").isNull();
            reader.request(Long.MAX_VALUE);
            while (!reader.completed.get() && reader.error.get() == null && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertThat(reader.error.get()).isNull();
            assertThat(reader.bytes).hasValue((long) chunks * chunkSize);
        }
    }
}
