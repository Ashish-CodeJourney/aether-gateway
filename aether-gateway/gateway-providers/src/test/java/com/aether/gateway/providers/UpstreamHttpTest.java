package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.Disposable;
import reactor.core.publisher.Hooks;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Issue #193: what happens to the connection when the gateway gives up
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
}
