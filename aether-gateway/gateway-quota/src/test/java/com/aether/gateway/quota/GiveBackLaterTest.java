package com.aether.gateway.quota;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(30)
class GiveBackLaterTest {

    private final GiveBackLater later = new GiveBackLater();

    /** Such as a Redis client that was closed because the gateway is shutting down. */
    @Test
    void aFailureThatTryingAgainCannotMendIsReportedAtOnce() throws Exception {
        var closed = new IllegalStateException("the client is closed");
        CompletableFuture<RuntimeException> reported = new CompletableFuture<>();

        later.giveBack(() -> {
            throw closed;
        }, reported::complete);

        assertThat(reported.get(10, TimeUnit.SECONDS)).isSameAs(closed);
    }

    @Test
    void anOutageDoesNotPileUpWorkWithoutLimit() {
        CountDownLatch redisIsBack = new CountDownLatch(1);
        IntStream.range(0, 10_000).forEach(i -> later.giveBack(() -> await(redisIsBack), e -> { }));
        CompletableFuture<RuntimeException> reported = new CompletableFuture<>();

        later.giveBack(() -> { }, reported::complete);

        assertThat(reported).isCompleted();
        redisIsBack.countDown();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
