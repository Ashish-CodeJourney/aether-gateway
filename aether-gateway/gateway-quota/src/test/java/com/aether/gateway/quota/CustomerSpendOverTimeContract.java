package com.aether.gateway.quota;

import com.aether.gateway.core.port.CustomerSpendPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** What becomes of what a request holds of its customer's budget when the request takes long, or its gateway dies. */
public abstract class CustomerSpendOverTimeContract {

    /** Five hours before the end of a month. */
    protected static final Instant START = Instant.parse("2026-11-30T19:00:00Z");
    protected static final Duration LEASE = Duration.ofMinutes(5);
    protected static final String CUSTOMER = "acme";
    private static final BigDecimal LIMIT = new BigDecimal("1.00");

    protected final String keyId = UUID.randomUUID().toString();

    protected abstract CustomerSpendPort spend();

    /** Lets time pass for the store, which starts at {@link #START}. */
    protected abstract void pass(Duration time);

    protected boolean admits(String requestId, String usd) {
        return spend().reserve(keyId, CUSTOMER, requestId, LIMIT, new BigDecimal(usd));
    }

    @Test
    void aLeakedHoldOfABusyCustomerIsGoneAtItsDeadline() {
        String leaked = UUID.randomUUID().toString();
        admits(leaked, "0.60");
        IntStream.range(0, 4).forEach(minute -> {
            pass(Duration.ofMinutes(1));
            String busy = UUID.randomUUID().toString();
            assertThat(admits(busy, "0.40")).isTrue();
            assertThat(admits(UUID.randomUUID().toString(), "0.10")).isFalse();
            spend().release(busy);
        });

        pass(Duration.ofMinutes(1).plusSeconds(2));

        assertThat(admits(UUID.randomUUID().toString(), "1.00")).isTrue();
    }

    @Test
    void aHoldThatIsRenewedIsKeptHoweverLongTheRequestTakes() {
        String stream = UUID.randomUUID().toString();
        admits(stream, "0.60");

        IntStream.range(0, 20).forEach(times -> {
            pass(LEASE.minusMinutes(1));
            spend().renew(stream);
        });

        assertThat(admits(UUID.randomUUID().toString(), "0.60")).isFalse();
        spend().release(stream);
        assertThat(admits(UUID.randomUUID().toString(), "0.60")).isTrue();
    }

    /** More than any store renews in one go, of two customers. */
    @Test
    void whatManyRequestsHoldIsRenewedTogether() {
        List<String> streams = IntStream.range(0, 250).mapToObj(i -> UUID.randomUUID().toString()).toList();
        streams.forEach(stream -> admits(stream, "0.004"));
        String ofAnother = UUID.randomUUID().toString();
        spend().reserve(keyId, "another", ofAnother, LIMIT, new BigDecimal("0.60"));
        String over = UUID.randomUUID().toString();
        spend().release(over);
        pass(LEASE.minusMinutes(1));

        spend().renewAll(Stream.concat(streams.stream(), Stream.of(ofAnother, over, "never-held")).toList());
        pass(LEASE.minusMinutes(1));

        assertThat(admits(UUID.randomUUID().toString(), "0.001")).as("all 250 are kept").isFalse();
        assertThat(spend().reserve(keyId, "another", UUID.randomUUID().toString(), LIMIT, new BigDecimal("0.60"))).isFalse();
        streams.forEach(spend()::release);
        assertThat(admits(UUID.randomUUID().toString(), "1.00")).as("and nothing else").isTrue();
    }

    @Test
    void renewingAHoldThatWasReleasedDoesNotTakeItAgain() {
        String over = UUID.randomUUID().toString();
        admits(over, "0.60");
        spend().release(over);

        spend().renew(over);
        spend().renew("never-held");

        assertThat(admits(UUID.randomUUID().toString(), "1.00")).isTrue();
    }

    @Test
    void aRequestAdmittedAgainUnderItsOwnIdIsNotCountedTwice() {
        String same = UUID.randomUUID().toString();

        assertThat(admits(same, "0.60")).isTrue();
        assertThat(admits(same, "0.60")).isTrue();
        assertThat(admits(UUID.randomUUID().toString(), "0.40")).isTrue();
        assertThat(admits(UUID.randomUUID().toString(), "0.10")).isFalse();
    }

    /** The month of the request log's row, which reports and invoices of the customer are made from. */
    @Test
    void aCostIsChargedToTheMonthItIsReportedIn() {
        String overMidnight = UUID.randomUUID().toString();
        admits(overMidnight, "0.60");
        pass(Duration.ofHours(6));
        spend().charge(keyId, CUSTOMER, new BigDecimal("0.30"));

        spend().release(overMidnight);

        assertThat(spend().spentThisMonth(keyId, CUSTOMER)).isEqualByComparingTo("0.30");
        assertThat(admits(UUID.randomUUID().toString(), "0.70")).isTrue();
    }
}
