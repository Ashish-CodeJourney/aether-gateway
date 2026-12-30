package com.aether.gateway.proxy.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(30)
class ExchangeEndTest {

    private final ExchangeEnd.Filter filter = new ExchangeEnd.Filter();

    private static MockServerWebExchange exchange() {
        return MockServerWebExchange.from(MockServerHttpRequest.get("/"));
    }

    @Test
    void anExchangeThatEndsByItselfCompletes() {
        assertThat(filter.filter(exchange(), exchange -> Mono.empty()).toFuture()).succeedsWithin(Duration.ofSeconds(5));
    }

    @Test
    void anExchangeThatFailsStillFails() {
        assertThat(filter.filter(exchange(), exchange -> Mono.error(new IllegalStateException("x"))).toFuture())
                .failsWithin(Duration.ofSeconds(5)).withThrowableThat().withCauseInstanceOf(IllegalStateException.class);
    }

    /** An empty answer would look like a success to its client. */
    @Test
    void endingAllCancelsWhatIsOpenOffTheCallersThreadAndAnswersNothing() {
        CompletableFuture<Boolean> mayBlock = new CompletableFuture<>();
        CompletableFuture<Void> told = new CompletableFuture<>();
        Mono<Void> open = filter.filter(exchange(), exchange -> Mono.deferContextual(context -> {
            ExchangeEnd.whenOver(context, () -> told.complete(null));
            return Mono.<Void>never().doOnCancel(() -> mayBlock.complete(!Schedulers.isInNonBlockingThread()));
        }));

        CompletableFuture<Void> answer = open.toFuture();
        filter.endAll();

        assertThat(mayBlock).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(false);
        assertThat(told).succeedsWithin(Duration.ofSeconds(5));
        assertThat(answer).failsWithin(Duration.ofMillis(200)).withThrowableOfType(TimeoutException.class);
    }

    @Test
    void anExchangeThatOpensAfterwardsIsCutToo() {
        filter.endAll();
        CompletableFuture<Void> cancelled = new CompletableFuture<>();

        filter.filter(exchange(), exchange -> Mono.<Void>never().doOnCancel(() -> cancelled.complete(null))).subscribe();

        assertThat(cancelled).succeedsWithin(Duration.ofSeconds(5));
    }
}
