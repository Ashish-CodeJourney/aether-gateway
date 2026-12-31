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
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Tells a controller that an exchange is over, answered or not. A
 * controller that answers with a stream hands the stream over and hears
 * nothing more unless it is read; when the client goes away in between, or
 * writing the headers fails, only the exchange as a whole knows.
 */
public final class ExchangeEnd {

    /** The request log's code of a request whose client went away. */
    static final String REQUEST_CANCELLED = "request_cancelled";
    /** The request log's code of a request that the gateway cut because it stops. */
    static final String GATEWAY_SHUTDOWN = "gateway_shutdown";

    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final BooleanSupplier gatewayStops;
    private final AtomicReference<String> cancelledAs = new AtomicReference<>();

    private ExchangeEnd(BooleanSupplier gatewayStops) {
        this.gatewayStops = gatewayStops;
    }

    /** The end of the exchange this context belongs to; outside of one, an end that never comes. */
    static ExchangeEnd of(ContextView context) {
        return context.<ExchangeEnd>getOrEmpty(ExchangeEnd.class).orElseGet(() -> new ExchangeEnd(() -> false));
    }

    /** Runs {@code listener} when the exchange is over. */
    void whenOver(Runnable listener) {
        listeners.add(listener);
    }

    /** Whether it was its client or the gateway that ended an exchange which was not answered in full, as an error code. */
    String cancelledAs() {
        String known = cancelledAs.get();
        return known != null ? known : now();
    }

    private String now() {
        return gatewayStops.getAsBoolean() ? GATEWAY_SHUTDOWN : REQUEST_CANCELLED;
    }

    private void isOver() {
        cancelledAs.compareAndSet(null, now());
    }

    @Component
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public static class Filter implements WebFilter {

        private final Set<Sinks.Empty<Void>> open = ConcurrentHashMap.newKeySet();
        private volatile boolean stopping;
        private volatile boolean stopped;

        /**
         * To be called just before the web server stops, which closes its
         * connections: from here on it is the gateway that ends an exchange.
         */
        public void webServerStops() {
            stopping = true;
        }

        /**
         * Ends every exchange that is not over, as if its client had gone
         * away. For the shutdown: a web server that stops leaves those that
         * have not begun to answer as they are until its event loops end,
         * which is after the stores where their requests give back quota
         * and are logged.
         */
        public void endAll() {
            stopping = true;
            stopped = true;
            // On threads that must not block, as when a client leaves: none waits for the end of another.
            open.forEach(cut -> Schedulers.parallel().schedule(cut::tryEmitEmpty));
        }

        /** To be called before the web server starts, which may be after it was stopped. */
        public void webServerStarts() {
            stopping = false;
            stopped = false;
        }

        /** An exchange that is cut gets no answer, since an empty 200 would pass for one: its connection closes when the gateway has stopped. */
        @Override
        public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
            return Mono.defer(() -> {
                ExchangeEnd end = new ExchangeEnd(() -> stopping);
                Sinks.Empty<Void> cut = Sinks.empty();
                AtomicBoolean wasCut = new AtomicBoolean();
                open.add(cut);
                if (stopped) {
                    open.remove(cut);
                    return Mono.never();
                }
                return chain.filter(exchange)
                        .doFinally(signal -> {
                            end.isOver();
                            end.listeners.forEach(Runnable::run);
                        })
                        .contextWrite(context -> context.put(ExchangeEnd.class, end))
                        // Outermost, so that it is known before what is cancelled asks.
                        .doOnCancel(end::isOver)
                        .takeUntilOther(cut.asMono().doOnTerminate(() -> wasCut.set(true)))
                        .doFinally(signal -> open.remove(cut))
                        .then(Mono.defer(() -> wasCut.get() ? Mono.never() : Mono.empty()));
            });
        }
    }
}
