package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.EndedBy;
import com.aether.gateway.core.domain.TimeoutBudget;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/**
 * The order in which one request tries the members of its chain.
 *
 * <p>Every member is tried once, in the chain's order, except that a
 * provider that has asked for a wait never holds a request up while
 * another could serve it:
 *
 * <ul>
 *   <li>one that asked <b>this</b> request to wait is come back to after
 *       that wait only if none of the members after it could be called;</li>
 *   <li>one that asked an <b>earlier</b> request to wait goes to the end
 *       of the chain. It is still called, without a wait, when no other
 *       member served the request: what it said to another request may
 *       not hold for this one, and it can speak for itself.</li>
 * </ul>
 *
 * Whether a member can be called is found out by trying it: an open
 * circuit, a full bulkhead or missing credentials turn the request away
 * without the provider being called.
 *
 * <p>The members do not have to be called in the chain's order, so the
 * walk also keeps which were tried, in the order they were, and which
 * one was called last.
 */
final class ChainWalk {

    /** A member to try. {@code failures} is how often it has failed this request, {@code readyAtNanos} when it may be asked again. */
    record Step(ChainMember member, int failures, Optional<Long> readyAtNanos, boolean leftForLast) {

        boolean isFirstTry() {
            return failures == 0 && !leftForLast;
        }

        Duration waitFrom(long nowNanos) {
            return readyAtNanos.map(readyAt -> Duration.ofNanos(Math.max(0, readyAt - nowNanos))).orElse(Duration.ZERO);
        }
    }

    private final Deque<ChainMember> ahead;
    private final Deque<ChainMember> leftForLast = new ArrayDeque<>();
    private final Deque<ChainMember> notYetPassedOver = new ArrayDeque<>();
    private final List<ChainMember> tried = new ArrayList<>();
    private final LongSupplier nanoClock;
    private final Consumer<String> onPassedOver;
    private Step comeBackTo;
    private ChainMember calledLast;

    ChainWalk(List<ChainMember> order, LongSupplier nanoClock, Consumer<String> onPassedOver) {
        this.ahead = new ArrayDeque<>(order);
        this.nanoClock = nanoClock;
        this.onPassedOver = onPassedOver;
    }

    Optional<Step> next() {
        if (!ahead.isEmpty()) {
            return Optional.of(new Step(ahead.poll(), 0, Optional.empty(), false));
        }
        if (comeBackTo != null) {
            Step again = comeBackTo;
            comeBackTo = null;
            return Optional.of(again);
        }
        notYetPassedOver.clear();
        return Optional.ofNullable(leftForLast.poll()).map(member -> new Step(member, 0, Optional.empty(), true));
    }

    /** Whether the request is over if the member being tried does not serve it. */
    boolean isAtItsEnd() {
        return ahead.isEmpty() && comeBackTo == null && leftForLast.isEmpty();
    }

    /**
     * Whether another member will be tried if the one being tried does not
     * serve the request. Members ahead count only when {@code eligible}
     * says that the request may be sent to them.
     */
    boolean goesOnAfterThis(Predicate<ChainMember> eligible) {
        return comeBackTo != null || !leftForLast.isEmpty() || ahead.stream().anyMatch(eligible);
    }

    void leaveForLast(ChainMember member) {
        leftForLast.add(member);
        notYetPassedOver.add(member);
    }

    /** The request has got to this member: it is called now, or turned away by its circuit breaker or bulkhead. */
    void trying(ChainMember member) {
        if (tried.isEmpty() || tried.getLast() != member) {
            tried.add(member);
        }
    }

    /** The member being tried for the first time turned out not to be one this request may be sent to, so it was not tried at all. */
    void notEligible(ChainMember member) {
        if (!tried.isEmpty() && tried.getLast() == member) {
            tried.removeLast();
        }
    }

    /** The providers that were tried, in the order they were; one the request came back to is there twice. */
    List<String> providersTried() {
        return tried.stream().map(ChainMember::provider).toList();
    }

    /** How many members of the chain were tried, however often. */
    int membersTried() {
        return (int) tried.stream().distinct().count();
    }

    /** The member that was called last; empty when none was called. */
    Optional<EndedBy> calledLast() {
        return Optional.ofNullable(calledLast).map(EndedBy::of);
    }

    /**
     * The wait before the member that has just failed is asked again;
     * empty when the request moves on. It does so whenever the member
     * asked for a wait and there are others to try, and comes back only
     * if none of those could be called. It neither waits nor comes back
     * when the member would still turn it away after that wait.
     */
    Optional<Duration> waitBeforeAnotherTry(Retries retries, ChainMember member, int failures, boolean askedAgainAfterThisFailure,
                                            Optional<Duration> retryAfter, TimeoutBudget budget, Door door) {
        if (retryAfter.filter(asked -> !door.isOpenAfter(asked)).isPresent()) {
            return Optional.empty();
        }
        if (retryAfter.isEmpty() || ahead.isEmpty()) {
            return retries.waitBeforeAnotherTry(failures, askedAgainAfterThisFailure, retryAfter, budget);
        }
        if (retries.allowAnotherTry(failures, askedAgainAfterThisFailure, retryAfter, budget)) {
            long readyAt = nanoClock.getAsLong() + retries.stretched(retryAfter.get()).toNanos();
            comeBackTo = new Step(member, failures, Optional.of(readyAt), false);
        }
        return Optional.empty();
    }

    /** A provider was called, so there is no need to go back to an earlier one, and those left for last so far have been passed over. */
    void called(ChainMember member) {
        calledLast = member;
        comeBackTo = null;
        notYetPassedOver.stream().map(ChainMember::provider).forEach(onPassedOver);
        notYetPassedOver.clear();
    }
}
