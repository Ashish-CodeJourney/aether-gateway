package com.aether.gateway.core.domain.timeout;

import java.time.Duration;
import java.util.concurrent.Flow;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Ends a stream whose source says nothing for too long: longer than one
 * limit before its first item, or longer than another between two items.
 * Ending it cancels the source.
 *
 * <p>Only the source's silence counts. The clock runs while the
 * subscriber has asked for items it has not been given, and at no other
 * time: not before it has asked for anything, not after it has been
 * given everything it asked for, and not while it is busy with an item.
 * A client that reads slowly, or stops reading, is therefore never taken
 * for a provider that stopped sending.
 */
public final class SilenceLimit {

    private SilenceLimit() {
    }

    /**
     * {@code source}, ended with {@code notStarted} when it sends no first
     * item within {@code first} of being asked, and with {@code wentSilent}
     * when a later item is more than {@code idle} in coming.
     */
    public static <T> Flow.Publisher<T> on(Flow.Publisher<T> source, Duration first, Duration idle,
                                           Supplier<? extends Throwable> notStarted, Supplier<? extends Throwable> wentSilent) {
        return subscriber -> source.subscribe(new Watch<>(subscriber, first, idle, notStarted, wentSilent));
    }

    /** One thread keeps the time; what a timeout sets off runs on a thread of its own, so nothing it does can hold up other timeouts. */
    private static final class Timers {
        private static final ScheduledThreadPoolExecutor CLOCK = clock();

        private static ScheduledThreadPoolExecutor clock() {
            ScheduledThreadPoolExecutor clock = new ScheduledThreadPoolExecutor(1,
                    Thread.ofPlatform().name("aether-upstream-timers").daemon(true).factory());
            clock.setRemoveOnCancelPolicy(true);
            return clock;
        }

        static ScheduledFuture<?> after(Duration limit, Runnable timeout) {
            return CLOCK.schedule(() -> {
                Thread.ofVirtual().name("aether-upstream-timeout").start(timeout);
            }, Math.max(0, limit.toNanos()), TimeUnit.NANOSECONDS);
        }
    }

    private static final class Watch<T> implements Flow.Subscriber<T>, Flow.Subscription {
        private final Flow.Subscriber<? super T> downstream;
        private final Duration first;
        private final Duration idle;
        private final Supplier<? extends Throwable> notStarted;
        private final Supplier<? extends Throwable> wentSilent;
        private final ReentrantLock lock = new ReentrantLock();

        private volatile Flow.Subscription upstream;
        private long asked;
        private long turn;
        private boolean started;
        private boolean delivering;
        private boolean ended;
        private ScheduledFuture<?> timer;

        private Watch(Flow.Subscriber<? super T> downstream, Duration first, Duration idle,
                      Supplier<? extends Throwable> notStarted, Supplier<? extends Throwable> wentSilent) {
            this.downstream = downstream;
            this.first = first;
            this.idle = idle;
            this.notStarted = notStarted;
            this.wentSilent = wentSilent;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            upstream = subscription;
            downstream.onSubscribe(this);
        }

        @Override
        public void request(long items) {
            if (items > 0) {
                lock.lock();
                try {
                    asked = asked + items < 0 ? Long.MAX_VALUE : asked + items;
                    startTheClockIfTheSourceOwesAnItem();
                } finally {
                    lock.unlock();
                }
            }
            upstream.request(items);
        }

        @Override
        public void onNext(T item) {
            lock.lock();
            try {
                if (ended) {
                    return;
                }
                turn++;
                stopTheClock();
                started = true;
                delivering = true;
                if (asked > 0 && asked != Long.MAX_VALUE) {
                    asked--;
                }
            } finally {
                lock.unlock();
            }
            try {
                downstream.onNext(item);
            } finally {
                lock.lock();
                try {
                    delivering = false;
                    startTheClockIfTheSourceOwesAnItem();
                } finally {
                    lock.unlock();
                }
            }
        }

        @Override
        public void onError(Throwable failure) {
            if (end()) {
                downstream.onError(failure);
            }
        }

        @Override
        public void onComplete() {
            if (end()) {
                downstream.onComplete();
            }
        }

        @Override
        public void cancel() {
            end();
            upstream.cancel();
        }

        /** Called with the lock held. */
        private void startTheClockIfTheSourceOwesAnItem() {
            if (ended || delivering || timer != null || asked == 0) {
                return;
            }
            long armedOn = turn;
            timer = Timers.after(started ? idle : first, () -> cutIfStillSilent(armedOn));
        }

        /** Called with the lock held. */
        private void stopTheClock() {
            if (timer != null) {
                timer.cancel(false);
                timer = null;
            }
        }

        private void cutIfStillSilent(long armedOn) {
            Throwable silence;
            lock.lock();
            try {
                if (ended || delivering || turn != armedOn) {
                    return;
                }
                ended = true;
                timer = null;
                silence = started ? wentSilent.get() : notStarted.get();
            } finally {
                lock.unlock();
            }
            try {
                upstream.cancel();
            } finally {
                downstream.onError(silence);
            }
        }

        private boolean end() {
            lock.lock();
            try {
                if (ended) {
                    return false;
                }
                ended = true;
                stopTheClock();
                return true;
            } finally {
                lock.unlock();
            }
        }
    }
}
