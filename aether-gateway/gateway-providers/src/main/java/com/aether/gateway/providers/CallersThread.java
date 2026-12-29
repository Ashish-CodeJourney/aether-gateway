package com.aether.gateway.providers;

import reactor.core.Disposable;
import reactor.core.Disposables;
import reactor.core.scheduler.Scheduler;

/**
 * Runs every task at once, on the thread that brings it. Reactor's own
 * immediate scheduler refuses tasks once its worker is disposed, so a
 * chunk that arrives in the moment its reader cancels is reported as an
 * error nobody receives. Here the task runs, finds the stream cancelled
 * and discards the chunk.
 */
final class CallersThread implements Scheduler {

    static final Scheduler SCHEDULER = new CallersThread();

    private CallersThread() {
    }

    @Override
    public Disposable schedule(Runnable task) {
        task.run();
        return Disposables.disposed();
    }

    @Override
    public Worker createWorker() {
        return new Worker() {
            @Override
            public Disposable schedule(Runnable task) {
                return SCHEDULER.schedule(task);
            }

            @Override
            public void dispose() {
            }
        };
    }
}
