package com.aether.gateway.providers;

import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.reactive.ClientHttpResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
     * The hand-over in slow motion. The caller goes away while the
     * response is on its way to the reader of its body: the cancel has
     * reached the connector but has not returned yet when the reader
     * arrives. An operator that cancels first and reports its own outcome
     * afterwards, as {@code take} and {@code takeUntilOther} do, is still
     * inside that cancel, so the failure the late reader is sent overtakes
     * the outcome.
     */
    @Test
    void aReaderThatComesAfterItsCallWasCancelledIsToldSoAndTheConnectionIsClosed() throws Exception {
        CountDownLatch responseArrived = new CountDownLatch(1);
        CountDownLatch connectorCancelled = new CountDownLatch(1);
        CountDownLatch readerTold = new CountDownLatch(1);
        CompletableFuture<Throwable> outcome = new CompletableFuture<>();
        try (StallingProvider stalled = StallingProvider.thatStallsBeforeTheFirstChunk("text/event-stream")) {
            Sinks.Empty<Void> callerGoesAway = Sinks.empty();
            WebClient client = UpstreamHttp.of(UpstreamTimeouts.DEFAULTS).web().baseUrl(stalled.baseUrl())
                    .filter((request, next) -> next.exchange(request)
                            .doFinally(cancelled -> {
                                connectorCancelled.countDown();
                                awaitUninterruptibly(readerTold);
                            })
                            .doOnNext(response -> {
                                responseArrived.countDown();
                                awaitUninterruptibly(connectorCancelled);
                            }))
                    .build();
            client.get().retrieve().bodyToFlux(String.class)
                    .takeUntilOther(callerGoesAway.asMono())
                    .subscribe(ignored -> { }, failure -> {
                        outcome.complete(failure);
                        readerTold.countDown();
                    }, () -> outcome.completeExceptionally(new AssertionError("completed before the late reader was told")));

            awaitUninterruptibly(responseArrived);
            callerGoesAway.tryEmitEmpty();

            assertThat(outcome.get(10, TimeUnit.SECONDS)).matches(CancellableJdkConnectorTest::isWhatALateReaderIsTold);
            awaitTheOnlyConnectionClosedByTheCaller(stalled);
        }
    }

    /** The one failure a caller that went away may still be sent, and no other: see {@link CancellableJdkConnector}. */
    static boolean isWhatALateReaderIsTold(Throwable failure) {
        return failure instanceof WebClientResponseException
                && failure.getCause() instanceof CancellationException cancelled
                && CancellableJdkConnector.GIVEN_UP.equals(cancelled.getMessage());
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("the hand-over did not get this far");
            }
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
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
