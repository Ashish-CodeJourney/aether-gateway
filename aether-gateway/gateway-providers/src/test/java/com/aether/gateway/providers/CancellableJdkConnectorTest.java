package com.aether.gateway.providers;

import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.reactive.ClientHttpResponse;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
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

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (stalled.connectionsClosedByTheCaller() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertThat(stalled.connectionsAccepted()).isEqualTo(1);
            assertThat(stalled.connectionsClosedByTheCaller()).as("connections the gateway closed").isEqualTo(1);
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

    private static int sizeOf(DataBuffer buffer) {
        int size = buffer.readableByteCount();
        DataBufferUtils.release(buffer);
        return size;
    }
}
