package com.aether.gateway.providers;

import org.junit.jupiter.api.Test;
import reactor.core.scheduler.Scheduler;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CallersThreadTest {

    /** A chunk may arrive in the moment its reader cancels. Refusing the task would be reported as an error nobody caused. */
    @Test
    void aTaskThatComesAfterTheWorkerWasDisposedStillRunsOnTheCallersThread() {
        List<Thread> ranOn = new ArrayList<>();
        Scheduler.Worker worker = CallersThread.SCHEDULER.createWorker();

        worker.schedule(() -> ranOn.add(Thread.currentThread()));
        worker.dispose();
        worker.schedule(() -> ranOn.add(Thread.currentThread()));

        assertThat(ranOn).containsExactly(Thread.currentThread(), Thread.currentThread());
    }
}
