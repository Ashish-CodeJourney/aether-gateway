package com.aether.gateway.router.resilience;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.TimeoutBudget;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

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
    private final LongSupplier nanoClock;
    private final Consumer<String> onPassedOver;
    private Step comeBackTo;
    private boolean onTheLast;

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
        onTheLast = true;
        return Optional.ofNullable(leftForLast.poll()).map(member -> new Step(member, 0, Optional.empty(), true));
    }

    /** Whether the request is over if the member being tried does not serve it. */
    boolean isAtItsEnd() {
        return ahead.isEmpty() && comeBackTo == null && leftForLast.isEmpty();
    }

    void leaveForLast(ChainMember member) {
        leftForLast.add(member);
    }

    /**
     * The wait before the member that has just failed is asked again;
     * empty when the request moves on. It does so whenever the member
     * asked for a wait and there are others to try, and comes back only
     * if none of those could be called.
     */
    Optional<Duration> waitBeforeAnotherTry(Retries retries, ChainMember member, int failures, boolean askedAgainAfterThisFailure,
                                            Optional<Duration> retryAfter, TimeoutBudget budget) {
        if (retryAfter.isEmpty() || ahead.isEmpty()) {
            return retries.waitBeforeAnotherTry(failures, askedAgainAfterThisFailure, retryAfter, budget);
        }
        if (retries.allowAnotherTry(failures, askedAgainAfterThisFailure, retryAfter, budget)) {
            long readyAt = nanoClock.getAsLong() + retries.stretched(retryAfter.get()).toNanos();
            comeBackTo = new Step(member, failures, Optional.of(readyAt), false);
        }
        return Optional.empty();
    }

    /** A provider was called, so there is no need to go back to an earlier one, and those left for last have been passed over. */
    void called() {
        comeBackTo = null;
        if (!onTheLast) {
            leftForLast.stream().map(ChainMember::provider).forEach(onPassedOver);
            onTheLast = true;
        }
    }
}
