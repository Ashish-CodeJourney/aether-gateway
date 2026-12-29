package com.aether.gateway.router.resilience;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** A call that is given up on is interrupted, whether or not its thread had already begun it. */
class InterruptibleCallTest {

    @Test
    void aCallGivenUpOnBeforeItsThreadBeganIsInterruptedAsItBegins() throws Exception {
        InterruptibleCall call = new InterruptibleCall();
        call.giveUp();
        CompletableFuture<Boolean> interrupted = new CompletableFuture<>();

        Thread.ofVirtual().start(() -> {
            call.begins();
            interrupted.complete(Thread.currentThread().isInterrupted());
        });

        assertThat(interrupted.get(10, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void aCallGivenUpOnWhileItWaitsForItsProviderIsInterruptedThere() throws Exception {
        InterruptibleCall call = new InterruptibleCall();
        CountDownLatch waiting = new CountDownLatch(1);
        CompletableFuture<Boolean> interrupted = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            call.begins();
            waiting.countDown();
            try {
                Thread.sleep(Duration.ofSeconds(30));
                interrupted.complete(false);
            } catch (InterruptedException e) {
                interrupted.complete(true);
            }
        });
        assertThat(waiting.await(10, TimeUnit.SECONDS)).isTrue();

        call.giveUp();

        assertThat(interrupted.get(10, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void theThreadThatGivesACallUpIsNotInterruptedItself() {
        InterruptibleCall call = new InterruptibleCall();

        call.giveUp();

        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }
}
