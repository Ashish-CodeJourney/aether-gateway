package com.aether.gateway.proxy.web;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import static com.aether.gateway.proxy.web.SettlementBench.streaming;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.RetryBackoff;
import com.aether.gateway.core.domain.UpstreamFailure;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.proxy.web.SettlementBench.Endpoint;
import com.aether.gateway.router.resilience.RetryRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.http.ResponseEntity;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static com.aether.gateway.proxy.web.SettlementBench.answers;
import static com.aether.gateway.proxy.web.SettlementBench.await;
import static com.aether.gateway.proxy.web.SettlementBench.chunk;
import static com.aether.gateway.proxy.web.SettlementBench.eventually;
import static com.aether.gateway.proxy.web.SettlementBench.failsWith;
import static com.aether.gateway.proxy.web.SettlementBench.lastChunk;
import static com.aether.gateway.proxy.web.SettlementBench.neverAnswers;
import static com.aether.gateway.proxy.web.SettlementBench.read;
import static org.assertj.core.api.Assertions.assertThat;

/** A client that goes away before any answer gives back what its request held, at once, and leaves a row in the log. */
@Timeout(120)
class AbandonedRequestTest {

    private final SettlementBench bench = new SettlementBench();

    private void abandonOneRequest(Endpoint endpoint) {
        Disposable client = read(bench.response(endpoint)).subscribe();
        await(bench.provider.called);
        client.dispose();
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void whatItReservedIsReleasedInFull(Endpoint endpoint) {
        bench.provider = neverAnswers();

        abandonOneRequest(endpoint);

        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertThat(bench.spend.calls).containsExactly("hold", "release");
        assertThat(bench.quota.usedTokens()).isZero();
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void aRequestNobodySubscribesToReservesNothing(Endpoint endpoint) {
        bench.response(endpoint);

        assertThat(bench.quota.calls).isEmpty();
        assertThat(bench.spend.calls).isEmpty();
        assertThat(bench.provider.called.getCount()).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void eachSubscriptionIsARequestOfItsOwnSettledOnce(Endpoint endpoint) {
        Mono<ResponseEntity<Object>> response = bench.response(endpoint);

        read(response).blockLast(SettlementBench.SOON);
        read(response).blockLast(SettlementBench.SOON);

        bench.awaitCalls(6, 4);
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 42", "free the slot", "reserve", "settle at 42", "free the slot");
        assertThat(bench.spend.calls).containsExactly("hold", "release", "hold", "release");
        assertThat(bench.quota.wrong).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = Endpoint.class, names = {"CHAT_STREAMED", "MESSAGES_STREAMED", "RESPONSES_STREAMED"})
    void aStreamedAnswerReadTwiceIsSettledOnce(Endpoint endpoint) {
        Flux<?> body = (Flux<?>) bench.response(endpoint).block(SettlementBench.SOON).getBody();

        body.blockLast(SettlementBench.SOON);
        body.onErrorResume(failed -> Mono.empty()).blockLast(SettlementBench.SOON);

        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 42", "free the slot");
        assertThat(bench.spend.calls).containsExactly("hold", "release");
    }

    /** The controller has reserved and has its stream, which does nothing until it is subscribed to. */
    @ParameterizedTest
    @EnumSource(value = Endpoint.class, names = {"CHAT_STREAMED", "MESSAGES_STREAMED", "RESPONSES_STREAMED"})
    void aClientThatLeavesBeforeTheStreamIsSubscribedToIsChargedNothing(Endpoint endpoint) {
        CountDownLatch streamGiven = new CountDownLatch(1);
        CountDownLatch clientLeft = new CountDownLatch(1);
        bench.streamUseCase = router -> request -> {
            var stream = router.stream(request);
            streamGiven.countDown();
            boolean left = false;
            while (!left) {
                try {
                    left = clientLeft.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException ofTheCancelledRequest) {
                    // its thread goes on until the client is known to be gone
                }
            }
            return stream;
        };
        Disposable client = read(bench.response(endpoint)).subscribe();
        await(streamGiven);

        client.dispose();
        clientLeft.countDown();

        bench.awaitCalls(3, 2);
        assertLoggedAsAbandoned(0, List.of());
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertThat(bench.spend.calls).containsExactly("hold", "release");
        assertThat(bench.provider.called.getCount()).isEqualTo(1);
    }

    /**
     * The connection is gone when the server comes to write: it has asked
     * the body for its first event by then, drops it and never cancels.
     */
    @ParameterizedTest
    @EnumSource(value = Endpoint.class, names = {"CHAT_STREAMED", "MESSAGES_STREAMED", "RESPONSES_STREAMED"})
    void aStreamThatCannotBeWrittenEndsWithItsExchange(Endpoint endpoint) {
        CountDownLatch providerCancelled = new CountDownLatch(1);
        bench.providerCallsAtOnce = 1;
        bench.provider = streaming(Flux.just(chunk("a")).concatWith(Flux.never()).doOnCancel(providerCancelled::countDown));
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/"));
        exchange.getResponse().setWriteHandler(body -> Mono.error(new java.io.IOException("connection closed before the answer was sent")));

        new ExchangeEnd.Filter().filter(exchange, answered -> bench.response(endpoint).flatMap(answer ->
                        answered.getResponse().writeAndFlushWith(((Flux<?>) answer.getBody()).map(event ->
                                Flux.just(new DefaultDataBufferFactory().wrap(event.toString().getBytes()))))))
                .onErrorResume(java.io.IOException.class, closed -> Mono.empty()).block(SettlementBench.SOON);

        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calls).hasSize(3).startsWith("reserve").endsWith("free the slot");
        assertThat(bench.spend.calls).containsExactly("hold", "release");
        assertThat(logged().status()).isEqualTo("CANCELLED");
        verify(bench.metrics).streamStarted();
        verify(bench.metrics, timeout(SettlementBench.SOON.toMillis())).streamEnded();
        await(providerCancelled);
        bench.provider = answers();
        assertThat(bench.response(Endpoint.CHAT).block(SettlementBench.SOON).getStatusCode().value())
                .as("the provider's only bulkhead slot is free again").isEqualTo(200);
    }

    /** The exchange is known to be over a moment before the cancellation reaches the stream that is about to be asked for. */
    @ParameterizedTest
    @EnumSource(value = Endpoint.class, names = {"CHAT_STREAMED", "MESSAGES_STREAMED", "RESPONSES_STREAMED"})
    void aStreamNotAskedForBecauseItsClientHadLeftIsNotAnAnswer(Endpoint endpoint) {
        CountDownLatch streamGiven = new CountDownLatch(1);
        CountDownLatch exchangeOver = new CountDownLatch(1);
        bench.streamUseCase = router -> request -> {
            var stream = router.stream(request);
            streamGiven.countDown();
            await(exchangeOver);
            return stream;
        };

        new ExchangeEnd.Filter().filter(MockServerWebExchange.from(MockServerHttpRequest.post("/")), exchange -> Mono.deferContextual(context -> {
            read(bench.response(endpoint)).contextWrite(context).subscribe();
            await(streamGiven);
            return Mono.empty();
        })).block(SettlementBench.SOON);
        exchangeOver.countDown();

        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertLoggedAsAbandoned(0, List.of());
        assertThat(bench.provider.called.getCount()).isEqualTo(1);
    }

    /** The client may go between the reservation being made and the request knowing how to log itself. */
    @Test
    void oneThatLearnsHowToLogItselfOnlyAfterItsClientLeftIsStillLoggedOnce() {
        AtomicReference<RequestInFlight> request = new AtomicReference<>();
        AtomicInteger rows = new AtomicInteger();
        RequestInFlight.watch(new QuotaHolds(bench.quota, failed -> { }), started -> {
            request.set(started);
            return Mono.never();
        }).subscribe().dispose();

        request.get().ifAbandoned(rows::incrementAndGet);

        eventually("the row is written", () -> rows.get() == 1);
    }

    @ParameterizedTest
    @EnumSource(value = Endpoint.class, names = {"CHAT_STREAMED", "MESSAGES_STREAMED", "RESPONSES_STREAMED"})
    void oneLeftInTheMiddleOfItsAnswerHasTheSameCodeAsOneLeftBeforeIt(Endpoint endpoint) {
        bench.provider = streaming(Flux.just(chunk("a")).concatWith(Flux.never()));
        CountDownLatch reading = new CountDownLatch(1);
        Disposable client = read(bench.response(endpoint)).subscribe(event -> reading.countDown());
        await(reading);

        client.dispose();

        assertThat(logged().status()).isEqualTo("CANCELLED");
        assertThat(logged().errorCode()).isEqualTo("request_cancelled");
    }

    /** So nothing of the request's thread, its interrupt or its context, can keep a reservation from being settled. */
    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void theStoresAreNeverCalledOnAThreadOfTheRequest(Endpoint endpoint) {
        read(bench.response(endpoint)).blockLast(SettlementBench.SOON);

        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calledOn).isNotEmpty().allSatisfy(thread -> assertThat(thread).startsWith("aether-quota-"));
    }

    /** What a tenant sees: one impatient client does not lock the key out. */
    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void aKeyAllowedOneRequestAtATimeCanMakeTheNext(Endpoint endpoint) {
        bench.concurrencyLimit = 1;
        bench.provider = neverAnswers();
        abandonOneRequest(endpoint);
        bench.awaitCalls(3, 2);
        bench.provider = answers();

        ResponseEntity<Object> next = bench.response(endpoint).block(SettlementBench.SOON);

        assertThat(next.getStatusCode().value()).isEqualTo(200);
    }

    private RequestLogEntry logged() {
        eventually("a row is written", () -> !bench.requestLog.isEmpty());
        assertThat(bench.requestLog).hasSize(1);
        return bench.requestLog.getFirst();
    }

    private void assertLoggedAsAbandoned(int attempts, List<String> tried) {
        RequestLogEntry row = logged();
        assertThat(row.status()).isEqualTo("CANCELLED");
        assertThat(row.errorCode()).isEqualTo("request_cancelled");
        assertThat(row.attemptCount()).isEqualTo(attempts);
        assertThat(row.failoverChain()).isEqualTo(tried);
        assertThat(row.costUsd()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(row.outputTokens()).isZero();
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void itIsLoggedWithTheAttemptMadeAndNoCost(Endpoint endpoint) {
        bench.provider = neverAnswers();

        abandonOneRequest(endpoint);

        assertLoggedAsAbandoned(1, List.of("only"));
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void oneThatWasWaitingToAskAgainIsLoggedWithTheAttemptBeforeTheWait(Endpoint endpoint) {
        bench.provider = failsWith(UpstreamFailure.httpStatus(429, "busy").withRetryAfter(Optional.of(Duration.ofSeconds(30))));
        bench.retries = new RetryRules(new RetryBackoff(0, 0), 1, Duration.ofMinutes(1));

        abandonOneRequest(endpoint);

        assertLoggedAsAbandoned(1, List.of("only"));
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void oneLeftWhileItsReservationWasBeingMadeIsLoggedAndChargedNothing(Endpoint endpoint) {
        CountDownLatch reserving = new CountDownLatch(1);
        CountDownLatch storeAnswers = new CountDownLatch(1);
        bench.quota.beforeReserving = () -> {
            reserving.countDown();
            await(storeAnswers);
        };
        Disposable client = read(bench.response(endpoint)).subscribe();
        await(reserving);

        client.dispose();
        storeAnswers.countDown();

        assertLoggedAsAbandoned(0, List.of());
        assertThat(logged().apiKeyId()).hasToString(SettlementBench.KEY_ID);
        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertThat(bench.spend.calls).containsExactly("hold", "release");
        assertThat(bench.provider.called.getCount()).isEqualTo(1);
    }

    /** The embeddings endpoint finishes its work without its client, but gives its quota back a second after the client left. */
    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void soIsOneWhoseStoreAnswersLongAfterItsClientLeft(Endpoint endpoint) {
        CountDownLatch reserving = new CountDownLatch(1);
        CountDownLatch storeAnswers = new CountDownLatch(1);
        bench.quota.beforeReserving = () -> {
            reserving.countDown();
            await(storeAnswers);
        };
        Disposable client = read(bench.response(endpoint)).subscribe();
        await(reserving);

        client.dispose();
        java.util.concurrent.locks.LockSupport.parkNanos(Duration.ofMillis(1500).toNanos());
        storeAnswers.countDown();

        assertLoggedAsAbandoned(0, List.of());
        assertThat(logged().apiKeyId()).hasToString(SettlementBench.KEY_ID);
        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertThat(bench.provider.called.getCount()).isEqualTo(1);
    }

    /** Its client left before the refusal could be sent. */
    @ParameterizedTest
    @EnumSource(value = Endpoint.class, names = "EMBEDDINGS", mode = EnumSource.Mode.EXCLUDE)
    void oneLeftWhileItWasBeingRefusedIsLoggedOnce(Endpoint endpoint) {
        CountDownLatch reserving = new CountDownLatch(1);
        CountDownLatch storeAnswers = new CountDownLatch(1);
        bench.concurrencyLimit = 0;
        bench.quota.beforeReserving = () -> {
            reserving.countDown();
            await(storeAnswers);
        };
        Disposable client = read(bench.response(endpoint)).subscribe();
        await(reserving);

        client.dispose();
        storeAnswers.countDown();

        assertLoggedAsAbandoned(0, List.of());
        assertThat(bench.spend.calls).isEmpty();
    }

    /** The cache, the PII policy and the like are asked between the reservation and the provider. */
    @ParameterizedTest
    @EnumSource(value = Endpoint.class, names = {"CHAT", "CHAT_STREAMED"})
    void oneLeftBeforeAProviderWasCalledCountsNoAttempt(Endpoint endpoint) {
        CountDownLatch lookingUpThePolicy = new CountDownLatch(1);
        bench.pii = keyId -> {
            lookingUpThePolicy.countDown();
            try {
                Thread.sleep(SettlementBench.SOON);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            throw new AssertionError("was not interrupted");
        };

        Disposable client = read(bench.response(endpoint)).subscribe();
        await(lookingUpThePolicy);
        client.dispose();

        assertLoggedAsAbandoned(0, List.of());
        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertThat(bench.provider.called.getCount()).isEqualTo(1);
    }

    @Test
    void oneThatTheProviderAnsweredAllTheSameIsChargedForWhatItUsed() {
        List<Boolean> interruptedWhileLogging = new CopyOnWriteArrayList<>();
        bench.logWriter = entry -> interruptedWhileLogging.add(Thread.currentThread().isInterrupted());
        CountDownLatch called = new CountDownLatch(1);
        bench.chatUseCase = Optional.of(new ChatCompletionUseCase() {
            @Override
            public ProviderResponse complete(com.aether.gateway.core.domain.ChatCompletionRequest request) {
                called.countDown();
                try {
                    Thread.sleep(SettlementBench.SOON);
                } catch (InterruptedException answeredAtTheLastMoment) {
                    Thread.currentThread().interrupt();
                    return SettlementBench.completion();
                }
                throw new AssertionError("was not interrupted");
            }
        });

        Disposable client = read(bench.response(Endpoint.CHAT)).subscribe();
        await(called);
        client.dispose();

        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 42", "free the slot");
        RequestLogEntry row = logged();
        assertThat(row.status()).isEqualTo("CANCELLED");
        assertThat(row.costUsd()).isPositive();
        assertThat(interruptedWhileLogging).as("only the call is interrupted, not what follows it").containsExactly(false);
    }

    @Test
    void anUpstreamCallThatDoesNotReactToBeingGivenUpDoesNotKeepTheReservation() {
        CountDownLatch called = new CountDownLatch(1);
        CountDownLatch end = new CountDownLatch(1);
        bench.chatUseCase = Optional.of(request -> {
            called.countDown();
            boolean ended = false;
            while (!ended) {
                try {
                    ended = end.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException ignored) {
                    // goes on, as code that swallows interrupts does
                }
            }
            return SettlementBench.completion();
        });

        Disposable client = read(bench.response(Endpoint.CHAT)).subscribe();
        await(called);
        client.dispose();
        bench.awaitCalls(3, 2);
        end.countDown();

        logged();
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        verify(bench.metrics, timeout(SettlementBench.SOON.toMillis())).recordQuotaSettleFailure("late_usage");
    }

    /** Netty cancels a request on its event loop; the stores must not be waited for there. */
    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void leavingOnAnEventLoopThreadBlocksItWithNothing(Endpoint endpoint) {
        List<String> blockedOn = new CopyOnWriteArrayList<>();
        Runnable check = () -> {
            if (Schedulers.isInNonBlockingThread()) {
                blockedOn.add(Thread.currentThread().getName());
            }
        };
        bench.provider = neverAnswers();
        bench.quota.beforeSettling = check;
        bench.spend.beforeReleasing = check;
        bench.logWriter = entry -> check.run();
        Disposable client = read(bench.response(endpoint)).subscribe();
        await(bench.provider.called);

        Mono.fromRunnable(client::dispose).subscribeOn(Schedulers.parallel()).block(SettlementBench.SOON);

        bench.awaitCalls(3, 2);
        logged();
        assertThat(blockedOn).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void leavingOnAnEventLoopThreadDoesNotWaitForAStoreThatIsDown(Endpoint endpoint) {
        CountDownLatch storeIsBack = new CountDownLatch(1);
        bench.provider = neverAnswers();
        bench.quota.beforeSettling = () -> await(storeIsBack);
        Disposable client = read(bench.response(endpoint)).subscribe();
        await(bench.provider.called);

        long nanos = Mono.fromCallable(() -> {
            long start = System.nanoTime();
            client.dispose();
            return System.nanoTime() - start;
        }).subscribeOn(Schedulers.parallel()).block(SettlementBench.SOON);
        assertThat(bench.spend.calls).containsExactly("hold");
        storeIsBack.countDown();

        assertThat(Duration.ofNanos(nanos)).isLessThan(QuotaHolds.PATIENCE);
        bench.awaitCalls(3, 2);
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void manyRequestsLeftAtAnyMomentLeaveNothingBehind(Endpoint endpoint) {
        int requests = 400;
        bench.concurrencyLimit = requests;
        bench.provider = new SettlementBench.Provider() {
            @Override
            ProviderResponse answer() {
                try {
                    Thread.sleep(3);
                } catch (InterruptedException e) {
                    throw new java.util.concurrent.CancellationException("interrupted");
                }
                return SettlementBench.completion();
            }

            @Override
            Flux<ProviderResponse.StreamChunk> chunks() {
                return Flux.just(chunk("a"), chunk("b"), chunk("c"), lastChunk()).delayElements(Duration.ofMillis(1));
            }
        };
        Random random = new Random(254);
        long[] patience = IntStream.range(0, requests).mapToLong(request -> random.nextLong(12_000_000)).toArray();

        List<Thread> clients = IntStream.range(0, requests).mapToObj(request -> Thread.ofVirtual().start(() -> {
            Disposable client = read(bench.response(endpoint)).onErrorResume(failed -> Flux.empty()).subscribe();
            java.util.concurrent.locks.LockSupport.parkNanos(patience[request]);
            client.dispose();
        })).toList();
        clients.forEach(client -> {
            try {
                assertThat(client.join(SettlementBench.SOON)).isTrue();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });

        // For good: a client may be gone while its reservation is still being made, to be given back right after.
        SettlementBench.eventuallyFor(Duration.ofMillis(500), "everything is given back", () -> bench.quota.open.isEmpty() && bench.quota.slots.isEmpty()
                && bench.spend.calls.stream().filter("hold"::equals).count() == bench.spend.calls.stream().filter("release"::equals).count());
        assertThat(bench.quota.wrong).isEmpty();
        assertThat(bench.quota.freeSlots(requests)).isEqualTo(requests);
        assertThat(bench.quota.usedTokens()).isEqualTo(bench.quota.calls.stream().filter(call -> call.startsWith("settle at "))
                .mapToLong(call -> Long.parseLong(call.substring("settle at ".length()))).sum());
    }
}
