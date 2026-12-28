package com.aether.gateway.providers;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.timeout.SilenceLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.reactive.ClientHttpResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/** What becomes of a response's connection when its caller goes away at the very moment the response is handed on. */
class CancellableJdkConnectorTest {

    private static final int CHUNKS = 50;
    private static final int CHUNK_SIZE = 4096;

    private static Mono<ClientHttpResponse> call(StallingProvider provider) {
        return new CancellableJdkConnector(UpstreamHttp.of(UpstreamTimeouts.DEFAULTS).client(), Duration.ofMinutes(1), Duration.ofMinutes(1))
                .connect(HttpMethod.GET, URI.create(provider.baseUrl()), request -> request.setComplete());
    }

    /** Does something with the response and goes away before the hand-over of the response has returned. */
    private static BaseSubscriber<ClientHttpResponse> goingAwayAfter(Consumer<ClientHttpResponse> whatItDoesWithTheResponse) {
        return new BaseSubscriber<>() {
            @Override
            protected void hookOnNext(ClientHttpResponse response) {
                whatItDoesWithTheResponse.accept(response);
                cancel();
            }
        };
    }

    @Test
    void aCallerThatGoesAwayWhileItIsHandedTheResponseLeavesNoConnectionOpen() throws InterruptedException {
        try (StallingProvider stalled = StallingProvider.thatStallsBeforeTheFirstChunk("text/event-stream")) {
            call(stalled).subscribe(goingAwayAfter(response -> { }));

            awaitTheOnlyConnectionClosedByTheCaller(stalled);
        }
    }

    @Test
    void aBodyThatIsAlreadyBeingReadIsReadToItsEndWhenTheCallThatBroughtItIsCancelled() throws Exception {
        CompletableFuture<Integer> bytesRead = new CompletableFuture<>();
        try (StallingProvider streaming = StallingProvider.thatStreams("text/event-stream", CHUNKS, CHUNK_SIZE)) {
            call(streaming).subscribe(goingAwayAfter(response -> response.getBody()
                    .map(CancellableJdkConnectorTest::sizeOf)
                    .reduce(0, Integer::sum)
                    .subscribe(bytesRead::complete, bytesRead::completeExceptionally)));

            assertThat(bytesRead.get(10, TimeUnit.SECONDS)).isEqualTo(CHUNKS * CHUNK_SIZE);
        }
    }

    /**
     * The hand-over in slow motion. The call is cancelled while its
     * response is on the way to the reader of its body: the cancel has
     * reached the connector but does not return until that reader, who
     * comes too late, has been told and the news has travelled all the way
     * down to whoever still listens.
     */
    private static final class SlowHandOver implements AutoCloseable {
        private final ExecutorService delivery = Executors.newSingleThreadExecutor();
        private final CountDownLatch responseArrived = new CountDownLatch(1);
        private final CountDownLatch connectorCancelled = new CountDownLatch(1);
        private final AtomicReference<Throwable> toldToTheReader = new AtomicReference<>();

        WebClient.Builder web() {
            return UpstreamHttp.of(UpstreamTimeouts.DEFAULTS).web().filter((request, next) -> next.exchange(request)
                    .publishOn(Schedulers.fromExecutor(delivery::execute))
                    .doFinally(cancelled -> {
                        connectorCancelled.countDown();
                        awaitTheEndOfTheDelivery();
                    })
                    .doOnNext(response -> {
                        responseArrived.countDown();
                        await(connectorCancelled);
                    })
                    .map(response -> response.mutate()
                            .body(body -> body.doOnError(failure -> toldToTheReader.compareAndSet(null, failure)))
                            .build()));
        }

        void awaitTheResponse() {
            await(responseArrived);
        }

        /** The response is delivered on one thread, which takes up nothing else until it is done. */
        private void awaitTheEndOfTheDelivery() {
            CountDownLatch delivered = new CountDownLatch(1);
            delivery.execute(delivered::countDown);
            await(delivered);
        }

        private static void await(CountDownLatch latch) {
            try {
                assertThat(latch.await(10, TimeUnit.SECONDS)).as("the hand-over got this far").isTrue();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        public void close() {
            delivery.shutdownNow();
        }
    }

    /**
     * An operator that cancels first and reports its own outcome
     * afterwards, as {@code take} and {@code takeUntilOther} do, is still
     * inside the cancel when the late reader is told, so that failure
     * overtakes the outcome.
     */
    @Test
    void aReaderThatComesAfterItsCallWasCancelledIsToldSoAndTheConnectionIsClosed() throws Exception {
        Sinks.Empty<Void> callerGoesAway = Sinks.empty();
        CompletableFuture<Throwable> outcome = new CompletableFuture<>();
        try (StallingProvider stalled = StallingProvider.thatStallsBeforeTheFirstChunk("text/event-stream");
             SlowHandOver handOver = new SlowHandOver()) {
            handOver.web().baseUrl(stalled.baseUrl()).build().get().retrieve().bodyToFlux(String.class)
                    .takeUntilOther(callerGoesAway.asMono())
                    .subscribe(ignored -> { }, outcome::complete, () -> outcome.complete(null));
            handOver.awaitTheResponse();

            callerGoesAway.tryEmitEmpty();

            assertThat(outcome.get(10, TimeUnit.SECONDS)).isNotNull().matches(CancellableJdkConnectorTest::isWhatALateReaderIsTold);
            awaitTheOnlyConnectionClosedByTheCaller(stalled);
        }
    }

    static List<UpstreamFailureFixtures.Fixture> everyProviderType() {
        return UpstreamFailureFixtures.all();
    }

    /**
     * How the router reads a stream, with the late reader's failure
     * arriving at the worst moment. The adapter is asked for a first chunk
     * at once, so that its response has arrived before the limit starts to
     * run.
     */
    private static Outcome cut(UpstreamFailureFixtures.Fixture type, Duration limit, Consumer<Outcome> then) throws InterruptedException {
        Outcome outcome = new Outcome();
        try (StallingProvider stalled = StallingProvider.thatStallsBeforeTheFirstChunk(type.wire().contentType());
             SlowHandOver handOver = new SlowHandOver()) {
            ProviderAdapter adapter = type.adapter(stalled.baseUrl(), UpstreamHttp.of(UpstreamTimeouts.DEFAULTS).rest(), handOver.web());
            var request = new ChatCompletionRequest(UpstreamFailureFixtures.MODEL, List.of(new ChatMessage("user", "hello")), true);
            SilenceLimit.on(askedAtOnce(adapter.invokeStreaming(request)), limit, limit,
                    () -> new TimeoutException("first chunk"), () -> new TimeoutException("idle")).subscribe(outcome);
            handOver.awaitTheResponse();

            outcome.subscription.request(1);
            then.accept(outcome);

            awaitTheOnlyConnectionClosedByTheCaller(stalled);
            handOver.awaitTheEndOfTheDelivery();
            assertThat(handOver.toldToTheReader.get()).isInstanceOf(CancellationException.class)
                    .hasMessage(CancellableJdkConnector.GIVEN_UP);
        }
        return outcome;
    }

    private static Flow.Publisher<ProviderResponse.StreamChunk> askedAtOnce(Flow.Publisher<ProviderResponse.StreamChunk> stream) {
        return JdkFlowAdapter.publisherToFlowPublisher(JdkFlowAdapter.flowPublisherToFlux(stream)
                .doOnSubscribe(subscription -> subscription.request(1)));
    }

    @ParameterizedTest
    @MethodSource("everyProviderType")
    void aStreamCutAtItsLimitJustAsItsResponseArrivesIsATimeout(UpstreamFailureFixtures.Fixture type) throws Exception {
        Outcome outcome = cut(type, Duration.ofMillis(20), waits -> { });

        assertThat(outcome.ended.get(10, TimeUnit.SECONDS)).get().isInstanceOf(TimeoutException.class);
    }

    @ParameterizedTest
    @MethodSource("everyProviderType")
    void aStreamWhoseReaderGoesAwayJustAsItsResponseArrivesReportsNoFailure(UpstreamFailureFixtures.Fixture type) throws Exception {
        Outcome outcome = cut(type, Duration.ofMinutes(1), reader -> reader.subscription.cancel());

        assertThat(outcome.ended).as("anything said to a reader that has gone away").isNotDone();
    }

    private static final class Outcome implements Flow.Subscriber<ProviderResponse.StreamChunk> {
        private final CompletableFuture<Optional<Throwable>> ended = new CompletableFuture<>();
        private volatile Flow.Subscription subscription;

        @Override
        public void onSubscribe(Flow.Subscription given) {
            subscription = given;
        }

        @Override
        public void onNext(ProviderResponse.StreamChunk chunk) {
        }

        @Override
        public void onError(Throwable failure) {
            ended.complete(Optional.of(failure));
        }

        @Override
        public void onComplete() {
            ended.complete(Optional.empty());
        }
    }

    /** The one failure a caller that went away may still be sent, and no other: see {@link CancellableJdkConnector}. */
    static boolean isWhatALateReaderIsTold(Throwable failure) {
        return failure instanceof WebClientResponseException
                && failure.getCause() instanceof CancellationException cancelled
                && CancellableJdkConnector.GIVEN_UP.equals(cancelled.getMessage());
    }

    private static void awaitTheOnlyConnectionClosedByTheCaller(StallingProvider provider) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (provider.connectionsClosedByTheCaller() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(provider.connectionsAccepted()).isEqualTo(1);
        assertThat(provider.connectionsClosedByTheCaller()).as("connections the gateway closed").isEqualTo(1);
    }

    private static int sizeOf(DataBuffer buffer) {
        int size = buffer.readableByteCount();
        DataBufferUtils.release(buffer);
        return size;
    }
}
