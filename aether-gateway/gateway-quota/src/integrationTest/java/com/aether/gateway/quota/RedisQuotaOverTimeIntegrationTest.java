package com.aether.gateway.quota;

import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.quota.inmemory.MutableClock;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class RedisQuotaOverTimeIntegrationTest extends QuotaOverTimeContract {

    private static RedisServer server;

    private final MutableClock clock = new MutableClock(START);
    private final RedisQuotaAdapter adapter = new RedisQuotaAdapter(new RedisTokenBucket(server.redis),
            new RedisConcurrencyCap(server.redis, LEASE), new RedisMonthlyBudget(server.redis, clock));

    @BeforeAll
    static void startRedis() {
        server = RedisServer.start();
    }

    @AfterAll
    static void stopRedis() {
        server.close();
    }

    @Override
    protected QuotaPort quota() {
        return adapter;
    }

    /** Slots live by the clock of Redis, which cannot be moved: their deadlines come nearer instead. */
    @Override
    protected void pass(Duration time) {
        clock.advance(time);
        server.redis.opsForZSet().rangeWithScores(slots(), 0, -1).forEach(slot ->
                server.redis.opsForZSet().incrementScore(slots(), slot.getValue(), -time.toMillis()));
    }

    private String slots() {
        return "q:slots:{q:conc:" + keyId + "}";
    }

    private String slotsOfAnOlderGateway() {
        return "q:conc:" + keyId;
    }

    private void anOlderGatewayAdmits(String requestId) {
        server.redis.opsForSet().add(slotsOfAnOlderGateway(), requestId);
        server.redis.expire(slotsOfAnOlderGateway(), Duration.ofMinutes(5));
    }

    @Test
    void agedOutSlotsAreRemovedAndNotOnlyIgnored() {
        IntStream.range(0, 10).forEach(i -> admits(10, "leaked-" + i));
        pass(LEASE.plusSeconds(1));

        admits(10, "next");

        assertThat(server.redis.opsForZSet().range(slots(), 0, -1)).containsExactly("next");
    }

    @Test
    void freeingASlotRemovesAgedOutOnesToo() {
        admits(10, "leaked");
        pass(LEASE.minusMinutes(1));
        admits(10, "ending");
        pass(Duration.ofMinutes(2));

        quota().releaseConcurrencySlot(keyId, "ending");

        assertThat(server.redis.hasKey(slots())).isFalse();
    }

    @Test
    void theSlotsOfAKeyNobodyUsesAnyMoreExpire() {
        admits(10, "leaked");
        assertThat(server.redis.getExpire(slots())).isBetween(LEASE.toSeconds() - 30, LEASE.toSeconds());
        server.redis.expire(slots(), Duration.ofSeconds(30));

        quota().renewConcurrencySlot(keyId, "leaked");

        assertThat(server.redis.getExpire(slots())).as("no slot goes before its deadline").isGreaterThan(LEASE.toSeconds() - 30);
    }

    /** Every gateway of a deployment should have the same lease; while it is being changed none may cut another's short. */
    @Test
    void aGatewayWithAShorterLeaseDoesNotShortenTheSlotsOfTheOthers() {
        admits(10, "long-lease");

        new RedisConcurrencyCap(server.redis, Duration.ofSeconds(10)).tryAcquire(keyId, 10, "short-lease");

        assertThat(server.redis.getExpire(slots())).isGreaterThan(LEASE.toSeconds() - 30);
    }

    @Test
    void theSlotsAnOlderGatewayHoldsCountDuringARollingUpgrade() {
        anOlderGatewayAdmits("old-1");
        anOlderGatewayAdmits("old-2");

        assertThat(admits(3, "new-1")).isTrue();
        assertThat(admits(3, "new-2")).isFalse();

        server.redis.opsForSet().remove(slotsOfAnOlderGateway(), "old-1");
        assertThat(admits(3, "new-2")).isTrue();
    }

    /** What an older gateway leaked goes five minutes after the last request an older gateway admitted, however busy the key is. */
    @Test
    void newerGatewaysDoNotKeepTheSlotsOfOlderOnesAlive() {
        anOlderGatewayAdmits("leaked");
        server.redis.expire(slotsOfAnOlderGateway(), Duration.ofSeconds(100));

        admits(3, "new-1");
        quota().renewConcurrencySlot(keyId, "new-1");
        quota().releaseConcurrencySlot(keyId, "new-1");

        assertThat(server.redis.getExpire(slotsOfAnOlderGateway())).isLessThanOrEqualTo(100);
    }

    @Test
    void theSlotsOfAKeyAreRenewedInOneRoundTrip() {
        var streams = IntStream.range(0, 200).mapToObj(i -> "stream-" + i).toList();
        streams.forEach(stream -> admits(200, stream));
        quota().renewConcurrencySlots("warm-up", List.of("r"));
        long before = server.scriptsRun();

        quota().renewConcurrencySlots(keyId, streams);

        assertThat(server.scriptsRun() - before).isEqualTo(1);
    }

    /** The client waits up to a minute for an answer; who renews cannot. */
    @Test
    void aRenewalThatIsNotAnsweredCanBeGivenUp() throws Exception {
        try (AnswerLosingProxy proxy = server.proxy()) {
            var cap = new RedisConcurrencyCap(server.connect("localhost", proxy.port(), Duration.ofMinutes(1)), LEASE);
            cap.tryAcquire(keyId, 1, "stream");
            proxy.holdAnswers();
            Thread renewing = Thread.ofVirtual().start(() -> cap.renewAll(keyId, List.of("stream")));
            assertThat(renewing.join(Duration.ofSeconds(1))).as("it waits for the answer").isFalse();

            renewing.interrupt();

            assertThat(renewing.join(Duration.ofSeconds(10))).isTrue();
        }
    }
}
