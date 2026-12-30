package com.aether.gateway.proxy.web;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;
import reactor.util.context.ContextView;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tells a controller that an exchange is over, answered or not. A
 * controller that answers with a stream hands the stream over and hears
 * nothing more unless it is read; when the client goes away in between, or
 * writing the headers fails, only the exchange as a whole knows.
 */
public final class ExchangeEnd {

    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    /** Runs {@code listener} when the exchange this context belongs to is over; never, outside of one. */
    static void whenOver(ContextView context, Runnable listener) {
        context.<ExchangeEnd>getOrEmpty(ExchangeEnd.class).ifPresent(exchange -> exchange.listeners.add(listener));
    }

    private ExchangeEnd() {
    }

    @Component
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public static class Filter implements WebFilter {

        private final Set<Sinks.Empty<Void>> open = ConcurrentHashMap.newKeySet();
        private volatile boolean stopped;

        /**
         * Ends every exchange that is not over, as if its client had gone
         * away. For the shutdown: a web server that stops leaves them as
         * they are until its connections are closed, which is after the
         * stores where their requests give back quota and are logged.
         */
        public void endAll() {
            stopped = true;
            // On threads that must not block, as when a client leaves: none waits for the end of another.
            open.forEach(cut -> Schedulers.parallel().schedule(cut::tryEmitEmpty));
        }

        @Override
        public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
            return Mono.defer(() -> {
                ExchangeEnd end = new ExchangeEnd();
                Sinks.Empty<Void> cut = Sinks.empty();
                AtomicBoolean abandoned = new AtomicBoolean();
                open.add(cut);
                if (stopped) {
                    cut.tryEmitEmpty();
                }
                return chain.filter(exchange)
                        .doFinally(signal -> {
                            open.remove(cut);
                            end.listeners.forEach(Runnable::run);
                        })
                        .contextWrite(context -> context.put(ExchangeEnd.class, end))
                        .doOnCancel(() -> abandoned.set(true))
                        .takeUntilOther(cut.asMono())
                        // Nothing is answered: an empty 200 would pass for one. The connection closes when the gateway has stopped.
                        .then(Mono.defer(() -> abandoned.get() ? Mono.never() : Mono.empty()));
            });
        }
    }
}
