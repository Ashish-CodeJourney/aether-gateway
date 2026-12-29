package com.aether.gateway.proxy.web;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import reactor.util.context.ContextView;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tells a controller that an exchange is over, answered or not. A
 * controller that answers with a stream hands the stream over and hears
 * nothing more unless it is read; when the client goes away in between, or
 * writing the headers fails, only the exchange as a whole knows.
 */
final class ExchangeEnd {

    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();

    /** Runs {@code listener} when the exchange this context belongs to is over; never, outside of one. */
    static void whenOver(ContextView context, Runnable listener) {
        context.<ExchangeEnd>getOrEmpty(ExchangeEnd.class).ifPresent(exchange -> exchange.listeners.add(listener));
    }

    @Component
    @Order(Ordered.HIGHEST_PRECEDENCE)
    static class Filter implements WebFilter {
        @Override
        public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
            ExchangeEnd end = new ExchangeEnd();
            return chain.filter(exchange)
                    .doFinally(signal -> end.listeners.forEach(Runnable::run))
                    .contextWrite(context -> context.put(ExchangeEnd.class, end));
        }
    }
}
