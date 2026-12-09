package com.aether.gateway.quota;

import com.aether.gateway.core.port.CustomerSpendPort;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

public abstract class CustomerSpendContract {

    protected abstract CustomerSpendPort spend();

    private static String id() {
        return UUID.randomUUID().toString();
    }

    @Test
    void aCustomerWithinBudgetIsAdmitted() {
        assertThat(spend().reserve(id(), "acme", id(), new BigDecimal("1.00"), new BigDecimal("0.40"))).isTrue();
    }

    @Test
    void anEstimateThatWouldOverrunTheBudgetIsRefused() {
        assertThat(spend().reserve(id(), "acme", id(), new BigDecimal("1.00"), new BigDecimal("1.01"))).isFalse();
    }

    @Test
    void inFlightReservationsCountAgainstTheBudget() {
        String key = id();
        BigDecimal limit = new BigDecimal("1.00");
        assertThat(spend().reserve(key, "acme", id(), limit, new BigDecimal("0.60"))).isTrue();

        assertThat(spend().reserve(key, "acme", id(), limit, new BigDecimal("0.60"))).isFalse();
    }

    @Test
    void releasingAReservationFreesItsShare() {
        String key = id();
        String first = id();
        BigDecimal limit = new BigDecimal("1.00");
        spend().reserve(key, "acme", first, limit, new BigDecimal("0.60"));

        spend().release(first);
        spend().release(first);

        assertThat(spend().reserve(key, "acme", id(), limit, new BigDecimal("0.60"))).isTrue();
    }

    @Test
    void chargedSpendAccumulatesAndExhaustsTheBudget() {
        String key = id();
        spend().charge(key, "acme", new BigDecimal("0.75"));
        spend().charge(key, "acme", new BigDecimal("0.25"));

        assertThat(spend().spentThisMonth(key, "acme")).isEqualByComparingTo("1.00");
        assertThat(spend().reserve(key, "acme", id(), new BigDecimal("1.00"), BigDecimal.ZERO)).isFalse();
    }

    @Test
    void oneCustomerSpendingDoesNotAffectAnother() {
        String key = id();
        spend().charge(key, "acme", new BigDecimal("5"));

        assertThat(spend().spentThisMonth(key, "globex")).isEqualByComparingTo("0");
        assertThat(spend().reserve(key, "globex", id(), new BigDecimal("1"), new BigDecimal("0.5"))).isTrue();
    }

    @Test
    void theSameCustomerIdUnderAnotherKeyIsSeparate() {
        String key = id();
        spend().charge(key, "acme", new BigDecimal("5"));

        assertThat(spend().spentThisMonth(id(), "acme")).isEqualByComparingTo("0");
    }

    @Test
    void concurrentReservationsNeverJointlyOverrunTheBudget() throws InterruptedException {
        String key = id();
        AtomicInteger admitted = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        var threads = IntStream.range(0, 20).mapToObj(i -> Thread.ofVirtual().start(() -> {
            try {
                start.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (spend().reserve(key, "acme", id(), new BigDecimal("1.00"), new BigDecimal("0.10"))) {
                admitted.incrementAndGet();
            }
        })).toList();
        start.countDown();
        for (Thread thread : threads) {
            thread.join();
        }

        assertThat(admitted.get()).isEqualTo(10);
    }
}
