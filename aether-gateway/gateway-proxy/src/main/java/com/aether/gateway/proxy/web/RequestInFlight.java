package com.aether.gateway.proxy.web;

import org.reactivestreams.Subscription;
import org.springframework.http.ResponseEntity;
import reactor.core.publisher.BaseSubscriber;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * One chat request from its arrival to its end, whatever that is. A
 * request ends in one place only: the step that answers it
 * {@linkplain #claimEnd() claims} its end and from then on settles its
 * {@link #hold()} and writes its log row. If the request is over before any
 * step has claimed it, because the client went away or a step failed, the
 * end is claimed here, the hold is released and an abandoned request is
 * logged.
 */
final class RequestInFlight {

    private final QuotaHolds.Hold hold;
    private final ExchangeEnd exchange;
    private final AtomicBoolean endClaimed = new AtomicBoolean();
    private final AtomicReference<Runnable> logAbandoned = new AtomicReference<>();
    private final AtomicReference<Flux<?>> unread = new AtomicReference<>();
    private final Sinks.Empty<Void> readerGone = Sinks.empty();
    private volatile boolean streamHandedOver;
    private volatile boolean endedAbandoned;
    private volatile boolean abandoned;
    private volatile boolean over;

    private RequestInFlight(QuotaHolds.Hold hold, ExchangeEnd exchange) {
        this.hold = hold;
        this.exchange = exchange;
    }

    /** Answers a request with {@code steps}, and sees to its end. */
    static Mono<ResponseEntity<Object>> watch(QuotaHolds holds, Function<RequestInFlight, Mono<ResponseEntity<Object>>> steps) {
        return Mono.deferContextual(context -> {
            RequestInFlight request = new RequestInFlight(holds.open(), ExchangeEnd.of(context));
            request.exchange.whenOver(request::readerIsGone);
            return steps.apply(request).doOnNext(request::answeredWith).doFinally(request::finished)
                    // Outermost, so that it is known before the steps are cancelled: one of them may fail of it, and end first.
                    .doOnCancel(() -> request.abandoned = true);
        });
    }

    QuotaHolds.Hold hold() {
        return hold;
    }

    /** Whether the caller is now the one that ends this request. False when it is over: nobody waits for an answer. */
    boolean claimEnd() {
        return endClaimed.compareAndSet(false, true);
    }

    /** How to log this request should its client go away now, or should it have gone just before. */
    void ifAbandoned(Runnable logRow) {
        logAbandoned.set(logRow);
        if (endedAbandoned) {
            logAsAbandoned();
        }
    }

    /** Whether the client is known to have gone away. */
    boolean isOver() {
        return over || abandoned;
    }

    /** The error code of this request when it {@linkplain #isOver() is over} without its answer: who ended it. */
    String cancelledAs() {
        return exchange.cancelledAs();
    }

    /**
     * The body of a streamed answer. {@code body} settles the request when
     * it ends or is cancelled, and it ends with the exchange at the latest:
     * a server that cannot write drops a body it has begun to read without
     * cancelling it. If its reader never comes it is subscribed to and
     * cancelled here.
     */
    <T> Flux<T> streamed(Flux<T> body) {
        unread.set(body);
        if (isOver()) {
            readerIsGone();
        }
        return Flux.defer(() -> unread.getAndSet(null) == null ? Flux.empty() : body.takeUntilOther(readerGone.asMono()));
    }

    private void answeredWith(ResponseEntity<Object> answer) {
        streamHandedOver = answer.getBody() instanceof Flux<?> && unread.get() != null;
    }

    private void finished(SignalType signal) {
        if (signal == SignalType.ON_COMPLETE && streamHandedOver && !abandoned) {
            return;
        }
        readerIsGone();
        if (claimEnd()) {
            hold.releaseSoon();
            if (abandoned) {
                endedAbandoned = true;
                logAsAbandoned();
            }
        }
    }

    /** On a thread of its own: the request's may have been interrupted, or must not block. */
    private void logAsAbandoned() {
        Optional.ofNullable(logAbandoned.getAndSet(null)).ifPresent(RequestInFlight::onAThreadOfItsOwn);
    }

    private void readerIsGone() {
        over = true;
        readerGone.tryEmitEmpty();
        Flux<?> body = unread.getAndSet(null);
        if (body != null) {
            body.subscribe(new BaseSubscriber<Object>() {
                @Override
                protected void hookOnSubscribe(Subscription subscription) {
                    subscription.cancel();
                }
            });
        }
    }

    /** Runs work that may block: here, unless this is a thread that must not. */
    static void offTheEventLoop(Runnable work) {
        if (Schedulers.isInNonBlockingThread()) {
            onAThreadOfItsOwn(work);
        } else {
            work.run();
        }
    }

    private static void onAThreadOfItsOwn(Runnable work) {
        Thread.ofVirtual().name("aether-request-end").start(work);
    }
}
