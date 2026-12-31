package com.aether.gateway.proxy.web;

import java.util.concurrent.locks.LockSupport;
import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.CustomerBudgets;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.quota.inmemory.InMemoryCustomerBudgetStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.net.ConnectException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static com.aether.gateway.proxy.web.SettlementBench.await;
import static com.aether.gateway.proxy.web.SettlementBench.eventually;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(60)
class QuotaHoldsTest {

    private static final ApiKeyContext KEY = new ApiKeyContext(SettlementBench.KEY_ID, null, 1, SettlementBench.MONTHLY_TOKENS);
    private static final IllegalStateException DOWN = new IllegalStateException("the store is down");

    private final SettlementBench.Ledger quota = new SettlementBench.Ledger();
    private final SettlementBench.Spend spend = new SettlementBench.Spend();
    private final List<String> failures = new CopyOnWriteArrayList<>();
    private final QuotaHolds holds = new QuotaHolds(quota, failures::add);

    private QuotaHolds.CustomerCharge budgetOf(String usd) {
        var budgets = new InMemoryCustomerBudgetStore();
        budgets.save(KEY.keyId(), new CustomerBudgets(new BigDecimal(usd), Map.of()));
        return new QuotaHolds.CustomerCharge(new CustomerBudgetGate(budgets, spend), RequestAttribution.fromHeaders("acme", null), BigDecimal.ONE);
    }

    private QuotaHolds.Outcome reserve(QuotaHolds.Hold hold, String requestId) {
        return hold.reserve(KEY, requestId, 100, budgetOf("1000"));
    }

    private void assertNothingIsHeld() {
        assertThat(quota.usedTokens()).isZero();
        assertThat(quota.freeSlots(1)).isEqualTo(1);
        assertThat(quota.wrong).isEmpty();
    }

    @Test
    void ofManyWhoSettleAtOnceExactlyOneDoes() {
        IntStream.range(0, 200).forEach(round -> {
            quota.calls.clear();
            spend.calls.clear();
            QuotaHolds.Hold hold = holds.open();
            reserve(hold, "r" + round);
            CountDownLatch start = new CountDownLatch(1);
            List<Thread> settlers = IntStream.range(0, 8).mapToObj(tokens -> Thread.ofVirtual().start(() -> {
                await(start);
                hold.settle(tokens);
            })).toList();
            start.countDown();
            settlers.forEach(QuotaHoldsTest::join);

            eventually("settled: " + quota.calls + spend.calls, () -> quota.calls.size() == 3 && spend.calls.size() == 2);
            assertThat(quota.wrong).isEmpty();
        });
        assertThat(quota.open).isEmpty();
        assertThat(quota.slots).isEmpty();
    }

    @Test
    void aHoldSettledWhileItIsBeingReservedKeepsNothing() {
        CountDownLatch reserving = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        quota.beforeReserving = () -> {
            reserving.countDown();
            await(goOn);
        };
        QuotaHolds.Hold hold = holds.open();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread request = Thread.ofVirtual().start(() -> {
            try {
                reserve(hold, "r1");
            } catch (RuntimeException e) {
                thrown.set(e);
            }
        });
        await(reserving);

        hold.release();
        goOn.countDown();
        join(request);

        assertThat(thrown.get()).isInstanceOf(CancellationException.class);
        assertThat(quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertThat(spend.calls).containsExactly("hold", "release");
        assertNothingIsHeld();
    }

    @Test
    void aCallerInterruptedWhileReservingKeepsNothing() {
        CountDownLatch reserving = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        quota.beforeReserving = () -> {
            reserving.countDown();
            await(goOn);
        };
        Thread request = Thread.ofVirtual().start(() ->
                assertThatThrownBy(() -> reserve(holds.open(), "r1")).isInstanceOf(CancellationException.class));
        await(reserving);

        request.interrupt();
        join(request);
        goOn.countDown();

        eventually("given back", () -> quota.calls.size() == 3 && spend.calls.size() == 2);
        assertNothingIsHeld();
    }

    @Test
    void anInterruptedCallerStillSettles() {
        QuotaHolds.Hold hold = holds.open();
        reserve(hold, "r1");
        List<Boolean> interruptedInTheStore = new CopyOnWriteArrayList<>();
        quota.beforeSettling = () -> interruptedInTheStore.add(Thread.currentThread().isInterrupted());

        join(Thread.ofVirtual().start(() -> {
            Thread.currentThread().interrupt();
            hold.settle(7);
        }));

        eventually("settled", () -> spend.calls.size() == 2);
        assertThat(quota.calls).containsExactly("reserve", "settle at 7", "free the slot");
        assertThat(interruptedInTheStore).containsExactly(false, false);
    }

    @Test
    void aReservationThatFailsHalfWayIsGivenBack() {
        spend.beforeReleasing = () -> { };
        var failing = new QuotaHolds.CustomerCharge(new CustomerBudgetGate(new com.aether.gateway.core.port.CustomerBudgetStorePort() {
            @Override
            public CustomerBudgets find(String keyId) {
                throw DOWN;
            }

            @Override
            public void save(String keyId, CustomerBudgets budgets) {
            }
        }, spend), RequestAttribution.fromHeaders("acme", null), BigDecimal.ONE);

        assertThatThrownBy(() -> holds.open().reserve(KEY, "r1", 100, failing)).isSameAs(DOWN);

        assertThat(quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertNothingIsHeld();
    }

    @Test
    void aCustomerOverItsBudgetLeavesNothingReservedOnTheKey() {
        assertThat(holds.open().reserve(KEY, "r1", 100, budgetOf("0"))).isEqualTo(new QuotaHolds.Outcome.OverCustomerBudget());

        assertThat(quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertThat(spend.calls).isEmpty();
        assertNothingIsHeld();
    }

    @Test
    void aRefusedReservationHoldsNothing() {
        reserve(holds.open(), "r1");
        QuotaHolds.Hold second = holds.open();

        assertThat(reserve(second, "r2")).isInstanceOfSatisfying(QuotaHolds.Outcome.Rejected.class,
                refused -> assertThat(refused.rejected().reason()).isEqualTo("concurrency_exceeded"));
        second.release();

        assertThat(quota.calls).containsExactly("reserve");
    }

    @Test
    void aStoreThatFailsAtOnePartIsCountedAndTheOtherPartsAreGivenBack() {
        QuotaHolds.Hold hold = holds.open();
        reserve(hold, "r1");
        quota.beforeSettling = () -> {
            quota.beforeSettling = () -> { };
            throw DOWN;
        };
        spend.beforeReleasing = () -> {
            throw DOWN;
        };

        hold.settle(5);

        assertThat(quota.calls).containsExactly("reserve", "settle at 5", "free the slot");
        assertThat(quota.freeSlots(1)).isEqualTo(1);
        assertThat(failures).containsExactly("tokens", "customer_budget");
    }

    @Test
    void aSlowStoreHoldsUpNobodyForLong() {
        CountDownLatch storeIsBack = new CountDownLatch(1);
        QuotaHolds.Hold hold = holds.open();
        reserve(hold, "r1");
        quota.beforeSettling = () -> await(storeIsBack);

        Mono.fromRunnable(() -> hold.settle(5)).subscribeOn(Schedulers.boundedElastic())
                .block(QuotaHolds.PATIENCE.plusSeconds(10));
        assertThat(spend.calls).as("the store has not answered yet").containsExactly("hold");
        storeIsBack.countDown();

        eventually("settled in the end", () -> spend.calls.size() == 2);
        assertThat(quota.usedTokens()).isEqualTo(5);
    }

    @Test
    void aThreadThatMustNotBlockDoesNotWaitForTheStore() {
        CountDownLatch storeIsBack = new CountDownLatch(1);
        QuotaHolds.Hold hold = holds.open();
        reserve(hold, "r1");
        quota.beforeSettling = () -> await(storeIsBack);
        List<Thread> settledOn = new CopyOnWriteArrayList<>();

        Mono.fromRunnable(() -> {
            hold.settleSoon(5);
            settledOn.add(Thread.currentThread());
            assertThat(quota.usedTokens()).as("not settled yet").isEqualTo(100);
            storeIsBack.countDown();
        }).subscribeOn(Schedulers.parallel()).block(Duration.ofSeconds(30));

        eventually("settled in the end", () -> spend.calls.size() == 2);
        assertThat(settledOn).singleElement().satisfies(thread -> assertThat(thread.isVirtual()).isFalse());
    }

    @Test
    void whatIsStillHeldAtShutdownIsReleased() {
        QuotaHolds.Hold forgotten = holds.open();
        reserve(forgotten, "r1");

        holds.giveBackAll(Duration.ofMillis(200));
        forgotten.settle(50);

        assertThat(quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertNothingIsHeld();
    }

    @Test
    void usageReportedAfterAGivenUpCallsReleaseIsNotTakenButIsCounted() {
        QuotaHolds.Hold hold = holds.open();
        reserve(hold, "r1");
        hold.releaseAfter(Duration.ZERO);
        SettlementBench.eventually("the hold is released", () -> quota.slots.isEmpty());

        hold.settle(42);
        hold.settle(42);

        assertThat(quota.usedTokens()).isZero();
        assertThat(failures).containsExactly("late_usage");
    }

    @Test
    void settlingTwiceOrReleasingAfterwardsIsNoLateUsage() {
        QuotaHolds.Hold hold = holds.open();
        reserve(hold, "r1");

        hold.settle(42);
        hold.releaseAfter(Duration.ZERO);
        hold.settle(42);

        assertThat(failures).isEmpty();
    }

    @Test
    void aGraceThatEndsAfterTheHoldWasSettledChangesNothing() throws InterruptedException {
        QuotaHolds.Hold hold = holds.open();
        reserve(hold, "r1");

        hold.releaseAfter(Duration.ofMillis(100));
        hold.settle(42);
        Thread.sleep(500);
        hold.settle(42);

        assertThat(quota.calls).containsExactly("reserve", "settle at 42", "free the slot");
        assertThat(failures).isEmpty();
    }

    @Test
    void aReservationStillBeingMadeAtShutdownIsGivenBackToo() {
        CountDownLatch reserving = new CountDownLatch(1);
        CountDownLatch storeAnswers = new CountDownLatch(1);
        quota.beforeReserving = () -> {
            reserving.countDown();
            SettlementBench.await(storeAnswers);
        };
        Thread request = Thread.ofVirtual().start(() -> reserve(holds.open(), "r1"));
        SettlementBench.await(reserving);
        Thread.ofVirtual().start(() -> {
            LockSupport.parkNanos(Duration.ofMillis(100).toNanos());
            storeAnswers.countDown();
        });

        holds.giveBackAll(Duration.ofSeconds(1));

        assertNothingIsHeld();
        assertThat(quota.calls).contains("reserve");
        join(request);
    }

    @Test
    void aShutdownAllowedToTakeForeverStillEndsOnceEverythingIsGivenBack() {
        QuotaHolds.Hold ending = holds.open();
        reserve(ending, "r1");
        Thread.ofVirtual().start(() -> {
            LockSupport.parkNanos(Duration.ofMillis(100).toNanos());
            ending.settle(50);
        });

        holds.giveBackAll(Duration.ofDays(200_000_000));

        assertThat(quota.calls).containsExactly("reserve", "settle at 50", "free the slot");
        assertThat(spend.calls).containsExactly("hold", "release");
    }

    /** A store that is down costs the shutdown its bound, once, however much is held. */
    @Test
    void theShutdownWaitsNoLongerThanItIsAllowedTo() {
        CountDownLatch storeIsBack = new CountDownLatch(1);
        IntStream.range(0, 20).forEach(request -> holds.open().reserve(
                new ApiKeyContext(KEY.keyId(), null, 100, null), "r" + request, 1, QuotaHolds.CustomerCharge.NONE));
        quota.beforeSettling = () -> SettlementBench.await(storeIsBack);

        long start = System.nanoTime();
        holds.giveBackAll(Duration.ofMillis(500));
        Duration took = Duration.ofNanos(System.nanoTime() - start);
        storeIsBack.countDown();

        assertThat(took).isBetween(Duration.ofMillis(450), Duration.ofSeconds(3));
    }

    @Test
    void whatRunningRequestsHoldIsRenewedAndNothingElse() {
        ApiKeyContext key = new ApiKeyContext(KEY.keyId(), null, 10, null);
        QuotaHolds.Hold running = holds.open();
        running.reserve(key, "running", 1, budgetOf("1000"));
        QuotaHolds.Hold over = holds.open();
        over.reserve(key, "over", 1, budgetOf("1000"));
        over.settle(1);
        holds.open();

        holds.renewAll(Duration.ZERO);

        assertThat(quota.renewed).containsExactly("running");
        assertThat(spend.renewed).containsExactly("running");
    }

    @Test
    void aRequestThatHasJustBegunNeedsNoRenewal() {
        reserve(holds.open(), "young");

        holds.renewAll(Duration.ofMinutes(1));

        assertThat(quota.renewed).isEmpty();
        assertThat(spend.renewed).isEmpty();
    }

    @Test
    void aRequestWithoutACustomersBudgetRenewsItsSlotOnly() {
        holds.open().reserve(KEY, "r1", 1, QuotaHolds.CustomerCharge.NONE);

        holds.renewAll(Duration.ZERO);

        assertThat(quota.renewed).containsExactly("r1");
        assertThat(spend.renewed).isEmpty();
    }

    @Test
    void aKeyWithoutAConcurrencyLimitHasNoSlotToRenew() {
        holds.open().reserve(new ApiKeyContext(KEY.keyId(), null, null, null), "r1", 1, budgetOf("1000"));

        holds.renewAll(Duration.ZERO);

        assertThat(quota.renewals).hasValue(0);
        assertThat(spend.renewed).containsExactly("r1");
    }

    @Test
    void aCustomerWithoutABudgetHoldsNothingToRenew() {
        var customer = new QuotaHolds.CustomerCharge(new CustomerBudgetGate(new InMemoryCustomerBudgetStore(), spend),
                RequestAttribution.fromHeaders("acme", null), BigDecimal.ONE);
        holds.open().reserve(KEY, "r1", 1, customer);

        holds.renewAll(Duration.ZERO);

        assertThat(spend.renewals).hasValue(0);
        assertThat(quota.renewed).containsExactly("r1");
    }

    /** One call for each would take a round of thousands of streams longer than their lease, when the store is not next door. */
    @Test
    void theStreamsOfAKeyAreRenewedInAFewCalls() {
        ApiKeyContext key = new ApiKeyContext(KEY.keyId(), null, 8_000, null);
        var customer = budgetOf("1000000");
        IntStream.range(0, 1_000).forEach(i -> holds.open().reserve(key, "r" + i, 1, customer));

        holds.renewAll(Duration.ZERO);

        assertThat(quota.renewed).hasSize(1_000).doesNotHaveDuplicates();
        assertThat(spend.renewed).hasSize(1_000).doesNotHaveDuplicates();
        assertThat(quota.renewals).hasValue(5);
        assertThat(spend.renewals).hasValue(5);
    }

    @Test
    void thoseOfManyKeysAreRenewedSideBySideButNotAllAtOnce() {
        AtomicInteger atOnce = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        IntStream.range(0, 500).forEach(i -> holds.open().reserve(
                new ApiKeyContext("key-" + i, null, 1, null), "r" + i, 1, QuotaHolds.CustomerCharge.NONE));
        quota.beforeRenewing = () -> {
            most.accumulateAndGet(atOnce.incrementAndGet(), Math::max);
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
            atOnce.decrementAndGet();
        };

        holds.renewAll(Duration.ofNanos(1));

        assertThat(quota.renewed).hasSize(500);
        assertThat(most.get()).isBetween(33, 128);
    }

    @Test
    void oneRenewalThatFailsDoesNotKeepTheOthersFromTheirs() {
        IntStream.range(0, 3).forEach(i -> holds.open().reserve(
                new ApiKeyContext("key-" + i, null, 1, null), "r" + i, 1, QuotaHolds.CustomerCharge.NONE));
        reserve(holds.open(), "of-a-customer");
        AtomicInteger calls = new AtomicInteger();
        quota.beforeRenewing = () -> {
            if (calls.getAndIncrement() == 0) {
                throw DOWN;
            }
        };

        holds.renewAll(Duration.ZERO);

        assertThat(quota.renewed).hasSize(3);
        assertThat(spend.renewed).containsExactly("of-a-customer");
        assertThat(failures).as("nothing was left behind").isEmpty();
    }

    /** The client of a store may wait a minute for an answer that is lost, which is longer than a lease can be. */
    @Test
    void aStoreThatDoesNotAnswerHoldsUpARoundOfRenewalsOnlyForAWhileAndIsAskedAgain() {
        reserve(holds.open(), "r1");
        CountDownLatch givenUp = new CountDownLatch(1);
        quota.beforeRenewing = () -> {
            LockSupport.parkNanos(Duration.ofMinutes(1).toNanos());
            givenUp.countDown();
            throw DOWN;
        };
        long start = System.nanoTime();

        holds.renewAll(Duration.ZERO);

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        await(givenUp);
        assertThat(spend.renewed).as("the other store answers").containsExactly("r1");
        quota.beforeRenewing = () -> { };
        holds.renewAll(Duration.ZERO);
        assertThat(quota.renewed).containsExactly("r1");
    }

    /** Else those at the end would lose their slots, round after round. */
    @Test
    void aStoreTooSlowForAllIsNotAskedForTheSameOnesFirstEveryTime() {
        IntStream.range(0, 400).forEach(i -> holds.open().reserve(
                new ApiKeyContext("key-" + i, null, 1, null), "r" + i, 1, QuotaHolds.CustomerCharge.NONE));

        IntStream.range(0, 2).forEach(round -> {
            AtomicInteger calls = new AtomicInteger();
            quota.beforeRenewing = () -> {
                if (calls.incrementAndGet() > 100) {
                    LockSupport.parkNanos(Duration.ofMinutes(1).toNanos());
                    throw DOWN;
                }
            };
            holds.renewAll(Duration.ofNanos(1));
        });

        assertThat(new HashSet<>(quota.renewed)).hasSizeGreaterThan(150);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aRoundThatFailsSaysHowManyAndWhyInOneLine(CapturedOutput output) {
        reserve(holds.open(), "r1");
        quota.beforeRenewing = () -> {
            throw new IllegalStateException("Unable to connect to Redis", new ConnectException("Connection refused"));
        };

        holds.renewAll(Duration.ZERO);

        assertThat(output.getAll().lines().filter(line -> line.contains("Could not renew"))).singleElement().asString()
                .contains("Could not renew 1 ", "Unable to connect to Redis", "ConnectException: Connection refused").doesNotContain("{}");
        assertThat(output).doesNotContain("\tat ");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aCustomerBudgetStoreThatIsDownDoesNotFillTheLog(CapturedOutput output) {
        spend.beforeReleasing = () -> {
            throw new IllegalStateException("Unable to connect to Redis", new ConnectException("Connection refused"));
        };
        ApiKeyContext key = new ApiKeyContext(KEY.keyId(), null, 100, null);

        IntStream.range(0, 50).forEach(i -> {
            QuotaHolds.Hold hold = holds.open();
            hold.reserve(key, "r" + i, 1, budgetOf("1000"));
            hold.settle(1);
        });

        assertThat(failures).as("each is counted").hasSize(50).containsOnly("customer_budget");
        assertThat(output.getAll().lines().filter(line -> line.contains("customer_budget"))).hasSizeBetween(1, 5).first().asString()
                .contains("r0", "ConnectException: Connection refused");
        assertThat(output).doesNotContain("\tat ");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void aSlowStoreDoesNotFillTheLogEither(CapturedOutput output) {
        CountDownLatch storeAnswers = new CountDownLatch(1);
        ApiKeyContext key = new ApiKeyContext(KEY.keyId(), null, 100, null);
        List<QuotaHolds.Hold> many = IntStream.range(0, 50).mapToObj(i -> {
            QuotaHolds.Hold hold = holds.open();
            hold.reserve(key, "r" + i, 1, QuotaHolds.CustomerCharge.NONE);
            return hold;
        }).toList();
        quota.beforeSettling = () -> await(storeAnswers);

        List<Thread> settling = many.stream().map(hold -> Thread.ofVirtual().start(() -> hold.settle(1))).toList();
        settling.forEach(QuotaHoldsTest::join);
        storeAnswers.countDown();

        assertThat(output.getAll().lines().filter(line -> line.contains("takes longer"))).hasSizeBetween(1, 3);
    }

    @Test
    void aShutdownEndsARoundOfRenewalsThatIsWaiting() throws InterruptedException {
        reserve(holds.open(), "r1");
        CountDownLatch asked = new CountDownLatch(1);
        quota.beforeRenewing = () -> {
            asked.countDown();
            LockSupport.parkNanos(Duration.ofMinutes(1).toNanos());
        };
        Thread round = Thread.ofVirtual().start(() -> {
            LockSupport.parkNanos(1);
            holds.renewAll(Duration.ofNanos(1));
        });
        await(asked);

        round.interrupt();

        assertThat(round.join(Duration.ofMillis(900))).isTrue();
    }

    @Test
    void theAgeOfTheOldestHoldShowsOneThatSomethingForgot() {
        assertThat(holds.oldestHold()).isZero();
        reserve(holds.open(), "forgotten");
        LockSupport.parkNanos(Duration.ofMillis(300).toNanos());
        holds.open().reserve(new ApiKeyContext("other", null, null, null), "young", 1, QuotaHolds.CustomerCharge.NONE);

        assertThat(holds.oldestHold()).isBetween(Duration.ofMillis(300), Duration.ofSeconds(30));
    }

    @Test
    void aHoldCountsUntilTheStoreHasWhatItHeld() {
        CountDownLatch storeAnswers = new CountDownLatch(1);
        QuotaHolds.Hold hold = holds.open();
        reserve(hold, "r1");
        quota.beforeSettling = () -> await(storeAnswers);

        hold.settle(1);
        assertThat(holds.oldestHold()).isGreaterThanOrEqualTo(QuotaHolds.PATIENCE);
        storeAnswers.countDown();

        eventually("nothing is held", () -> holds.oldestHold().isZero());
    }

    private static void join(Thread thread) {
        try {
            assertThat(thread.join(SettlementBench.SOON)).isTrue();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
