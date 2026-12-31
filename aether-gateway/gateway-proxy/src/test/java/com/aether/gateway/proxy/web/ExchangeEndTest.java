package com.aether.gateway.proxy.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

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
            ExchangeEnd.of(context).whenOver(() -> told.complete(null));
            return Mono.<Void>never().doOnCancel(() -> mayBlock.complete(!Schedulers.isInNonBlockingThread()));
        }));

        CompletableFuture<Void> answer = open.toFuture();
        filter.endAll();

        assertThat(mayBlock).succeedsWithin(Duration.ofSeconds(5)).isEqualTo(false);
        assertThat(told).succeedsWithin(Duration.ofSeconds(5));
        assertThat(answer).failsWithin(Duration.ofMillis(200)).withThrowableOfType(TimeoutException.class);
    }

    /** Nor is it begun: what it would need is closing. */
    @Test
    void anExchangeThatOpensAfterwardsIsNotBegunAndGetsNoAnswer() {
        filter.endAll();
        AtomicBoolean begun = new AtomicBoolean();

        CompletableFuture<Void> answer = filter.filter(exchange(), exchange -> Mono.fromRunnable(() -> begun.set(true))).toFuture();

        assertThat(answer).failsWithin(Duration.ofMillis(200)).withThrowableOfType(TimeoutException.class);
        assertThat(begun).isFalse();
    }

    @Test
    void aFilterThatIsStartedAgainAnswersAgain() {
        filter.webServerStops();
        filter.endAll();

        filter.webServerStarts();

        assertThat(filter.filter(exchange(), exchange -> Mono.empty()).toFuture()).succeedsWithin(Duration.ofSeconds(5));
        assertThat(codeOfOneCancelledBy(Disposable::dispose)).isEqualTo("request_cancelled");
    }

    @Test
    void aClientThatLeavesIsToldFromAGatewayThatStops() {
        assertThat(codeOfOneCancelledBy(Disposable::dispose)).isEqualTo("request_cancelled");
        assertThat(codeOfOneCancelledBy(open -> filter.endAll())).isEqualTo("gateway_shutdown");
    }

    /** A web server that stops closes its connections, which looks as if the clients had left. */
    @Test
    void aConnectionThatClosesOnceTheWebServerStopsWasNotClosedByTheClient() {
        filter.webServerStops();

        assertThat(codeOfOneCancelledBy(Disposable::dispose)).isEqualTo("gateway_shutdown");
    }

    /** Its row may be written a moment later than it left. */
    @Test
    void aClientThatLeftBeforeTheWebServerStopsStaysOneThatLeft() {
        AtomicReference<ExchangeEnd> end = new AtomicReference<>();
        filter.filter(exchange(), exchange -> Mono.deferContextual(context -> {
            end.set(ExchangeEnd.of(context));
            return Mono.<Void>never();
        })).subscribe().dispose();

        filter.webServerStops();

        assertThat(end.get().cancelledAs()).isEqualTo("request_cancelled");
    }

    private String codeOfOneCancelledBy(Consumer<Disposable> ending) {
        CompletableFuture<String> code = new CompletableFuture<>();
        ending.accept(filter.filter(exchange(), exchange -> Mono.deferContextual(context ->
                Mono.<Void>never().doOnCancel(() -> code.complete(ExchangeEnd.of(context).cancelledAs())))).subscribe());
        return code.orTimeout(5, TimeUnit.SECONDS).join();
    }
}
