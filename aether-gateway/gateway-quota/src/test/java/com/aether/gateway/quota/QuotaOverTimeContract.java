package com.aether.gateway.quota;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.port.QuotaPort;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** What every quota store promises about requests that take long, and about gateways that die with requests in flight. */
public abstract class QuotaOverTimeContract {

    /** Five hours before the end of a month. */
    protected static final Instant START = Instant.parse("2026-11-30T19:00:00Z");
    protected static final Duration LEASE = Duration.ofMinutes(5);
    private static final Duration HOURS = Duration.ofHours(4);
    private static final Duration INTO_THE_NEXT_MONTH = Duration.ofHours(6);

    protected final String keyId = UUID.randomUUID().toString();
    private final ApiKeyContext budgeted = new ApiKeyContext(keyId, null, null, 1_000L);
    private final ApiKeyContext withoutBudget = new ApiKeyContext(keyId, null, null, null);

    protected abstract QuotaPort quota();

    /** Lets time pass for the store, which starts at {@link #START}. */
    protected abstract void pass(Duration time);

    private void assertUsedThisMonth(long tokens) {
        assertThat(quota().checkAndReserve(budgeted, "probe-" + UUID.randomUUID(), 1_001 - tokens))
                .isEqualTo(new QuotaDecision.Rejected("budget_exceeded", 1_000 - tokens));
    }

    protected boolean admits(int concurrencyLimit, String requestId) {
        return quota().checkAndReserve(new ApiKeyContext(keyId, null, concurrencyLimit, null), requestId, 1) instanceof QuotaDecision.Allowed;
    }

    @Test
    void aRequestOfHoursIsChargedExactlyItsUsage() {
        quota().checkAndReserve(budgeted, "long", 101);
        pass(HOURS);

        quota().reconcile(keyId, "long", 18);

        assertUsedThisMonth(18);
    }

    @Test
    void aClientThatLeavesAfterHoursGetsEverythingBack() {
        quota().checkAndReserve(budgeted, "long", 101);
        pass(HOURS);

        quota().reconcile(keyId, "long", 0);

        assertUsedThisMonth(0);
    }

    @Test
    void anEstimateNeverSettledStaysCounted() {
        quota().checkAndReserve(budgeted, "lost", 101);

        pass(HOURS);

        assertUsedThisMonth(101);
    }

    @Test
    void aRequestThatEndsInTheNextMonthIsChargedToTheMonthItBeganIn() {
        quota().checkAndReserve(budgeted, "over-midnight", 800);
        pass(INTO_THE_NEXT_MONTH);

        quota().reconcile(keyId, "over-midnight", 100);

        assertUsedThisMonth(0);
    }

    @Test
    void soIsOneThatUsedMoreThanItsEstimate() {
        quota().checkAndReserve(budgeted, "over-midnight", 100);
        pass(INTO_THE_NEXT_MONTH);

        quota().reconcile(keyId, "over-midnight", 800);

        assertUsedThisMonth(0);
    }

    @Test
    void soIsOneOfAKeyThatHadNoBudget() {
        quota().checkAndReserve(withoutBudget, "over-midnight", 100);
        pass(INTO_THE_NEXT_MONTH);

        quota().reconcile(keyId, "over-midnight", 800);

        assertUsedThisMonth(0);
    }

    @Test
    void usageOfAKeyWithoutABudgetCountsOnceItGetsOne() {
        quota().checkAndReserve(withoutBudget, "r", 100);
        quota().reconcile(keyId, "r", 30);

        assertUsedThisMonth(30);
    }

    /** A batch settles the difference to its estimate when it ends, which may be next month. */
    @Test
    void usageThatWasNeverReservedIsChargedToTheMonthItIsReportedIn() {
        quota().checkAndReserve(budgeted, "batch", 500);
        quota().reconcile(keyId, "batch", 500);
        pass(INTO_THE_NEXT_MONTH);

        quota().reconcile(keyId, "batch-settle", 40);

        assertUsedThisMonth(40);
    }

    @Test
    void aLeakedSlotOfABusyKeyIsFreeAgainAtItsDeadline() {
        admits(2, "leaked");
        IntStream.range(0, 4).forEach(minute -> {
            pass(Duration.ofMinutes(1));
            assertThat(admits(2, "busy-" + minute)).isTrue();
            assertThat(admits(2, "one-too-many")).as("the leaked slot counts until its deadline").isFalse();
            quota().releaseConcurrencySlot(keyId, "busy-" + minute);
        });

        pass(Duration.ofMinutes(1).plusSeconds(1));

        assertThat(admits(2, "a")).isTrue();
        assertThat(admits(2, "b")).as("the whole limit is there again").isTrue();
        assertThat(admits(2, "c")).isFalse();
    }

    @Test
    void aSlotThatIsRenewedIsKeptHoweverLongTheRequestTakes() {
        admits(1, "stream");

        IntStream.range(0, 100).forEach(times -> {
            pass(LEASE.minusMinutes(1));
            quota().renewConcurrencySlot(keyId, "stream");
        });

        assertThat(admits(1, "other")).isFalse();
        quota().releaseConcurrencySlot(keyId, "stream");
        assertThat(admits(1, "other")).isTrue();
    }

    @Test
    void aSlotAgesOutOneLeaseAfterItsLastRenewal() {
        admits(1, "stream");
        pass(LEASE.minusMinutes(1));
        quota().renewConcurrencySlot(keyId, "stream");

        pass(LEASE.minusSeconds(5));
        assertThat(admits(1, "too-early")).isFalse();
        pass(Duration.ofSeconds(6));

        assertThat(admits(1, "in-time")).isTrue();
    }

    @Test
    void renewingASlotThatWasFreedDoesNotTakeItAgain() {
        admits(1, "over");
        quota().releaseConcurrencySlot(keyId, "over");

        quota().renewConcurrencySlot(keyId, "over");
        quota().renewConcurrencySlot(keyId, "never-admitted");

        assertThat(admits(1, "next")).isTrue();
    }

    /** More than any store renews in one go. */
    @Test
    void theSlotsOfManyRequestsAreRenewedTogether() {
        List<String> streams = IntStream.range(0, 450).mapToObj(i -> "stream-" + i).toList();
        streams.forEach(stream -> admits(451, stream));
        admits(451, "over");
        quota().releaseConcurrencySlot(keyId, "over");
        pass(LEASE.minusMinutes(1));

        quota().renewConcurrencySlots(keyId, Stream.concat(streams.stream(), Stream.of("over", "never-admitted")).toList());
        pass(LEASE.minusMinutes(1));

        assertThat(admits(450, "one-too-many")).as("every slot was kept").isFalse();
        assertThat(admits(451, "the-last")).as("and none was taken").isTrue();
    }

    @Test
    void aLeakedSlotIsFreedAlsoWhenAnOlderOneIsStillRenewed() {
        admits(2, "stream");
        pass(Duration.ofMinutes(1));
        admits(2, "leaked");
        pass(Duration.ofMinutes(3));
        quota().renewConcurrencySlot(keyId, "stream");

        pass(Duration.ofMinutes(2).plusSeconds(1));

        assertThat(admits(2, "next")).isTrue();
        assertThat(admits(2, "one-too-many")).as("the stream keeps its slot").isFalse();
    }

    @Test
    void renewingNothingDoesNothing() {
        quota().renewConcurrencySlots(keyId, List.of());

        assertThat(admits(1, "next")).isTrue();
    }

    @Test
    void aRequestAdmittedAgainUnderItsOwnIdNeedsNoSecondSlot() {
        assertThat(admits(1, "same")).isTrue();
        assertThat(admits(1, "same")).isTrue();
        assertThat(admits(1, "other")).isFalse();
    }
}
