package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestAttribution;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.quota.internal.SettleFailureLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Gatherers;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Takes what a request needs from its key (reserved tokens, a concurrency
 * slot, its customer's budget) and gives it back once. A request opens
 * one {@link Hold}, reserves through it, and settles it however it ends.
 *
 * <p>The quota's stores are only ever called on virtual threads of this
 * class. A request's own thread may be interrupted because its client went
 * away, which would make the store's client give up half way, or may be an
 * event loop, which must not wait. A step of a request that may block
 * settles with {@link Hold#settle} and waits for the stores, no longer
 * than {@link #PATIENCE}, so that a client's next request finds the slot
 * free and a store that is down does not hold up an answer. What reacts to
 * a signal settles with {@link Hold#settleSoon}, which does not wait on a
 * thread that must not.
 */
public final class QuotaHolds {

    private static final Logger log = LoggerFactory.getLogger(QuotaHolds.class);
    /** How long an answer waits for its reservation to be settled before it is sent anyway. */
    static final Duration PATIENCE = Duration.ofSeconds(1);

    /** Few enough for a store to renew within a millisecond, during which Redis does nothing else. */
    private static final int RENEWED_PER_CALL = 200;
    private static final int RENEWALS_AT_ONCE = 128;

    private static final Duration LONGEST_SHUTDOWN = Duration.ofDays(1);
    /** Reported to {@code onFailure}: usage that was reported when the reservation had already been released without it. */
    static final String LATE_USAGE = "late_usage";
    private static final Executor THREADS =
            Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("aether-quota-", 1).factory());
    private static final ThreadFactory RENEWAL_THREADS = Thread.ofVirtual().name("aether-quota-renewal-", 1).factory();

    private final SettleFailureLog failures = new SettleFailureLog(log::warn);
    private final SettleFailureLog slowSettlements = new SettleFailureLog(log::warn);
    private final QuotaPort quota;
    private final Consumer<String> onFailure;
    private final Set<Hold> unsettled = ConcurrentHashMap.newKeySet();

    /**
     * {@code onFailure} is told what could not be given back,
     * {@code tokens}, {@code concurrency_slot} or {@code customer_budget},
     * and of {@code late_usage}: tokens that were not taken from the quota
     * because they were reported after the reservation had been released.
     */
    public QuotaHolds(QuotaPort quota, Consumer<String> onFailure) {
        this.quota = quota;
        this.onFailure = onFailure;
    }

    /** What became of a reservation. */
    public sealed interface Outcome {
        record Admitted(QuotaDecision.Allowed allowed) implements Outcome {
        }

        record Rejected(QuotaDecision.Rejected rejected) implements Outcome {
        }

        /** The key had quota, but the request's end customer is over its monthly budget. */
        record OverCustomerBudget() implements Outcome {
        }
    }

    /** The end customer's budget a request is also held against. */
    public record CustomerCharge(CustomerBudgetGate budgets, RequestAttribution attribution, BigDecimal estimateUsd) {
        /** For a request that no customer's budget limits. */
        public static final CustomerCharge NONE = new CustomerCharge(CustomerBudgetGate.NONE, RequestAttribution.NONE, BigDecimal.ZERO);
    }

    private sealed interface State {
    }

    private enum NothingYet implements State { INSTANCE }

    /** What was taken: tokens always, a slot only of a key with a concurrency limit. */
    private record Reserved(String keyId, String requestId, boolean slot, CustomerBudgetGate budgets, Optional<String> heldForCustomer,
                            long sinceNanos) implements State {
        static Reserved ofKey(ApiKeyContext key, String requestId) {
            return new Reserved(key.keyId(), requestId, key.concurrencyLimit() != null, CustomerBudgetGate.NONE, Optional.empty(), System.nanoTime());
        }

        Reserved alsoIn(CustomerBudgetGate customers, Optional<String> customerId) {
            return new Reserved(keyId, requestId, slot, customers, customerId, sinceNanos);
        }

        boolean isOlderThan(Duration age) {
            return System.nanoTime() - sinceNanos >= age.toNanos();
        }
    }

    /** What is renewed in one call: the slots of a key, or what is held of one customer's budget. */
    private sealed interface Shared {
        record SlotsOf(String keyId) implements Shared {
        }

        record BudgetOf(String keyId, String customerId, CustomerBudgetGate budgets) implements Shared {
        }
    }

    private record Renewal(Shared of, List<String> requestIds) {
    }

    /** {@code UNHEARD}: released because nobody said in time what was used. */
    private enum Settled implements State { INSTANCE, UNHEARD }

    /** What one request holds: nothing at first. */
    public Hold open() {
        return new Hold();
    }

    /**
     * One request's reservation. {@link #settle} may be called by any
     * number of callers at any time, also while the reservation is still
     * being made: the state is taken out in one atomic step, so exactly
     * one of them gives back what there is.
     */
    public final class Hold {
        private final AtomicReference<State> state = new AtomicReference<>(NothingYet.INSTANCE);
        private volatile long reservingSinceNanos;

        private Hold() {
        }

        /**
         * Reserves, waiting for the answer. A caller that is interrupted
         * meanwhile holds nothing: what is being reserved is given back
         * as soon as it has been.
         *
         * @throws CancellationException when the caller was interrupted or the hold has been settled
         */
        public Outcome reserve(ApiKeyContext key, String requestId, long estimatedTokens, CustomerCharge customer) {
            CompletableFuture<Outcome> outcome = CompletableFuture.supplyAsync(
                    () -> reserveNow(key, requestId, estimatedTokens, customer), THREADS);
            try {
                return outcome.get();
            } catch (InterruptedException callerGone) {
                settle(0);
                Thread.currentThread().interrupt();
                throw new CancellationException("the request was given up while its quota was being reserved");
            } catch (ExecutionException e) {
                if (e.getCause() instanceof Error error) {
                    throw error;
                }
                throw e.getCause() instanceof RuntimeException unchecked ? unchecked : new IllegalStateException(e.getCause());
            }
        }

        private Outcome reserveNow(ApiKeyContext key, String requestId, long estimatedTokens, CustomerCharge customer) {
            if (state.get() != NothingYet.INSTANCE) {
                throw new CancellationException("the request was over before its quota was reserved");
            }
            reservingSinceNanos = System.nanoTime();
            unsettled.add(this);
            try {
                return reserveCounted(key, requestId, estimatedTokens, customer);
            } finally {
                if (!(state.get() instanceof Reserved)) {
                    unsettled.remove(this);
                }
            }
        }

        private Outcome reserveCounted(ApiKeyContext key, String requestId, long estimatedTokens, CustomerCharge customer) {
            QuotaDecision decision;
            try {
                decision = quota.checkAndReserve(key, requestId, estimatedTokens);
            } catch (RuntimeException unknownWhatWasReserved) {
                giveBack(Reserved.ofKey(key, requestId), 0);
                throw unknownWhatWasReserved;
            }
            if (decision instanceof QuotaDecision.Rejected rejected) {
                return new Outcome.Rejected(rejected);
            }
            QuotaDecision.Allowed allowed = (QuotaDecision.Allowed) decision;
            Reserved ofKey = Reserved.ofKey(key, allowed.requestId());
            CustomerBudgetGate.Admission admission;
            try {
                admission = customer.budgets().hold(key.keyId(), customer.attribution(), allowed.requestId(), customer.estimateUsd());
            } catch (RuntimeException unknownWhatIsHeld) {
                giveBack(ofKey.alsoIn(customer.budgets(), Optional.empty()), 0);
                throw unknownWhatIsHeld;
            }
            if (admission == CustomerBudgetGate.Admission.REFUSED) {
                giveBack(ofKey, 0);
                return new Outcome.OverCustomerBudget();
            }
            Reserved reserved = ofKey.alsoIn(customer.budgets(), admission == CustomerBudgetGate.Admission.HELD
                    ? Optional.of(customer.attribution().customerId())
                    : Optional.empty());
            if (!state.compareAndSet(NothingYet.INSTANCE, reserved)) {
                giveBack(reserved, 0);
                throw new CancellationException("the request was over before its quota was reserved");
            }
            return new Outcome.Admitted(allowed);
        }

        /**
         * Ends the hold: the reserved tokens are replaced with
         * {@code actualTokens} and the rest is released. Only the first
         * call does anything. Never throws. Waits, briefly: not for an event loop.
         */
        public void settle(long actualTokens) {
            settling(actualTokens).ifPresent(QuotaHolds.this::waitFor);
        }

        /** {@link #settle} for a caller that may be on an event loop: there, it does not wait. */
        void settleSoon(long actualTokens) {
            settling(actualTokens).filter(settling -> !Schedulers.isInNonBlockingThread()).ifPresent(QuotaHolds.this::waitFor);
        }

        private Optional<Future<?>> settling(long actualTokens) {
            State was = state.getAndSet(Settled.INSTANCE);
            if (was == Settled.UNHEARD && actualTokens > 0) {
                countFailure(LATE_USAGE);
            }
            return was instanceof Reserved reserved ? Optional.of(givingBack(reserved, actualTokens)) : Optional.empty();
        }

        private void releaseUnheard() {
            if (state.getAndUpdate(was -> was == Settled.INSTANCE ? was : Settled.UNHEARD) instanceof Reserved reserved) {
                givingBack(reserved, 0);
            }
        }

        private Future<?> givingBack(Reserved reserved, long actualTokens) {
            return CompletableFuture.runAsync(() -> giveBackAndForget(reserved, actualTokens), THREADS);
        }

        private void giveBackAndForget(Reserved reserved, long actualTokens) {
            giveBack(reserved, actualTokens);
            unsettled.remove(this);
        }

        /** {@link #settle} for a request that used nothing, or whose use nobody knows of. Safe to call after any other end. */
        public void release() {
            settle(0);
        }

        /** {@link #release} for a caller that may be on an event loop. */
        void releaseSoon() {
            settleSoon(0);
        }

        /** {@link #release}, unless someone who knows what was used settles the hold within {@code grace}. */
        void releaseAfter(Duration grace) {
            if (!(state.get() instanceof Settled)) {
                CompletableFuture.delayedExecutor(grace.toMillis(), TimeUnit.MILLISECONDS, THREADS).execute(this::releaseUnheard);
            }
        }
    }

    /**
     * Keeps the concurrency slot and the customer-budget hold of every
     * request still running that has had them for {@code heldFor} or
     * longer. Both age out unless they are renewed, so that a gateway that
     * dies does not keep them. To be called every {@code heldFor}; a call
     * gives up after half of that, or a second if that is longer, when the
     * stores do not answer. Never throws: what was not renewed is tried
     * again by the next call.
     */
    public void renewAll(Duration heldFor) {
        List<Renewal> renewals = renewalsOf(unsettled.stream()
                .flatMap(hold -> hold.state.get() instanceof Reserved reserved && reserved.isOlderThan(heldFor) ? Stream.of(reserved) : Stream.empty())
                .toList());
        if (renewals.isEmpty()) {
            return;
        }
        Duration half = heldFor.dividedBy(2);
        Duration patience = half.compareTo(PATIENCE) > 0 ? half : PATIENCE;
        ExecutorService round = Executors.newFixedThreadPool(Math.min(RENEWALS_AT_ONCE, renewals.size()), RENEWAL_THREADS);
        try {
            List<Future<Void>> outcomes = round.invokeAll(renewals.stream().map(this::call).toList(), patience.toMillis(), TimeUnit.MILLISECONDS);
            reportFailed(renewals, outcomes);
        } catch (InterruptedException shuttingDown) {
            Thread.currentThread().interrupt();
        } finally {
            round.shutdownNow();
        }
    }

    /** In random order, so that a round that has to end early does not leave out the same requests every time. */
    private static List<Renewal> renewalsOf(List<Reserved> held) {
        Map<Shared, List<String>> requestIds = new LinkedHashMap<>();
        held.forEach(reserved -> {
            if (reserved.slot()) {
                requestIds.computeIfAbsent(new Shared.SlotsOf(reserved.keyId()), of -> new ArrayList<>()).add(reserved.requestId());
            }
            reserved.heldForCustomer().ifPresent(customer -> requestIds
                    .computeIfAbsent(new Shared.BudgetOf(reserved.keyId(), customer, reserved.budgets()), of -> new ArrayList<>())
                    .add(reserved.requestId()));
        });
        List<Renewal> renewals = requestIds.entrySet().stream()
                .flatMap(shared -> shared.getValue().stream()
                        .gather(Gatherers.windowFixed(RENEWED_PER_CALL))
                        .map(some -> new Renewal(shared.getKey(), some)))
                .collect(Collectors.toCollection(ArrayList::new));
        Collections.shuffle(renewals);
        return renewals;
    }

    private Callable<Void> call(Renewal renewal) {
        return () -> {
            switch (renewal.of()) {
                case Shared.SlotsOf(String keyId) -> quota.renewConcurrencySlots(keyId, renewal.requestIds());
                case Shared.BudgetOf budget -> budget.budgets().renewAll(renewal.requestIds());
            }
            return null;
        };
    }

    private static void reportFailed(List<Renewal> renewals, List<Future<Void>> outcomes) {
        List<Integer> failed = IntStream.range(0, renewals.size()).filter(i -> outcomes.get(i).state() != Future.State.SUCCESS).boxed().toList();
        if (failed.isEmpty()) {
            return;
        }
        int holds = failed.stream().mapToInt(i -> renewals.get(i).requestIds().size()).sum();
        String why = failed.stream().map(outcomes::get).filter(outcome -> outcome.state() == Future.State.FAILED).findFirst()
                .map(outcome -> SettleFailureLog.causesOf(outcome.exceptionNow())).orElse("the store did not answer in time");
        log.warn("Could not renew {} concurrency slots and customer-budget holds of running requests: {}. It is tried again; "
                + "those not renewed in time stop counting", holds, why);
    }

    /**
     * How long ago the oldest hold that is not settled yet was reserved;
     * zero without any. As old as the longest request that is running,
     * unless something forgot to settle: such a hold is renewed for ever.
     */
    public Duration oldestHold() {
        long now = System.nanoTime();
        return Duration.ofNanos(unsettled.stream().mapToLong(hold -> Math.max(0, now - hold.reservingSinceNanos)).max().orElse(0));
    }

    /** Each part on its own, so that one that fails leaves none of the others held. */
    private void giveBack(Reserved reserved, long actualTokens) {
        step("tokens", reserved, () -> quota.reconcile(reserved.keyId(), reserved.requestId(), actualTokens));
        step("concurrency_slot", reserved, () -> quota.releaseConcurrencySlot(reserved.keyId(), reserved.requestId()));
        if (reserved.budgets() != CustomerBudgetGate.NONE) {
            step("customer_budget", reserved, () -> reserved.budgets().release(reserved.requestId()));
        }
    }

    private void step(String what, Reserved reserved, Runnable settlement) {
        try {
            settlement.run();
        } catch (RuntimeException | Error e) {
            failures.failed(what, reserved.keyId(), reserved.requestId(), e);
            countFailure(what);
        }
    }

    private void countFailure(String what) {
        try {
            onFailure.accept(what);
        } catch (RuntimeException e) {
            log.warn("Could not count a failed settlement", e);
        }
    }

    private void waitFor(Future<?> settlement) {
        try {
            settlement.get(PATIENCE.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException callerGone) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException slowStore) {
            slowSettlements.log("slow_settlement", "Settling a request's quota takes longer than " + PATIENCE.toSeconds()
                    + " s; its answer is sent meanwhile");
        } catch (ExecutionException e) {
            log.warn("Could not settle a request's quota", e.getCause());
        }
    }

    /**
     * For the shutdown of the gateway, while the stores can still be
     * reached: gives requests that are ending half of {@code allowed} to
     * settle, then releases what is still held, so that nothing stays
     * reserved. Returns after {@code allowed} at the latest, whatever the
     * stores do; more than a day counts as a day.
     */
    public void giveBackAll(Duration allowed) {
        Duration half = (allowed.compareTo(LONGEST_SHUTDOWN) > 0 ? LONGEST_SHUTDOWN : allowed).dividedBy(2);
        if (settledWithin(half)) {
            return;
        }
        Set.copyOf(unsettled).forEach(Hold::releaseUnheard);
        if (!settledWithin(half)) {
            log.warn("{} requests could not give back their quota before the shutdown", unsettled.size());
        }
    }

    private boolean settledWithin(Duration patience) {
        long deadline = System.nanoTime() + patience.toNanos();
        while (!unsettled.isEmpty() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return unsettled.isEmpty();
    }
}
