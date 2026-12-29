package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The next provider is called on the thread the preparation failed on. An
 * interrupt of that thread would pass for a caller that has gone away.
 */
class PreparedStreamTest {

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final CountDownLatch failureSeen = new CountDownLatch(1);

    /** The preparation has failed before the thread that asked for it learns that it was started. */
    @BeforeEach
    void aSchedulerThatIsOvertakenByItsTask() {
        Schedulers.setFactory(new Schedulers.Factory() {
            @Override
            public Scheduler newBoundedElastic(int threadCap, int queuedTaskCap, ThreadFactory factory, int ttlSeconds) {
                return new Scheduler() {
                    @Override
                    public Disposable schedule(Runnable task) {
                        Future<?> running = threads.submit(task);
                        await(failureSeen);
                        return () -> running.cancel(true);
                    }

                    @Override
                    public Worker createWorker() {
                        throw new UnsupportedOperationException();
                    }
                };
            }
        });
    }

    @AfterEach
    void theUsualSchedulers() {
        Schedulers.resetFactory();
        threads.shutdownNow();
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private String whatFollows(Flow.Publisher<StreamChunk> stream) {
        return JdkFlowAdapter.flowPublisherToFlux(stream).map(StreamChunk::deltaContent).onErrorResume(failure -> {
            failureSeen.countDown();
            try {
                Thread.sleep(200);
                return Flux.just("after " + failure.getMessage());
            } catch (InterruptedException e) {
                return Flux.just("interrupted");
            }
        }).blockLast(Duration.ofSeconds(10));
    }

    @Test
    void aPreparationThatFailsDoesNotInterruptWhatFollowsIt() {
        assertThat(whatFollows(PreparedStream.after(() -> {
            throw new IllegalStateException("the preparation");
        }, prepared -> null))).isEqualTo("after the preparation");
    }

    @Test
    void aCallThatIsRefusedDoesNotInterruptWhatFollowsIt() {
        assertThat(whatFollows(PreparedStream.after(() -> "prepared", prepared -> {
            throw new IllegalStateException("the call");
        }))).isEqualTo("after the call");
    }
}
