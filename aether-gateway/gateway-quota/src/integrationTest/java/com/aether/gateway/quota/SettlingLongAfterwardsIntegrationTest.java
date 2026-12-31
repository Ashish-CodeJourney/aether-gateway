package com.aether.gateway.quota;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.quota.inmemory.MutableClock;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/** What a request is charged does not depend on how long it took, on a key still being there, or on an answer of Redis arriving. */
@Timeout(120)
class SettlingLongAfterwardsIntegrationTest {

    private static final long BUDGET = 1_000_000;

    private static RedisServer server;

    private final String keyId = UUID.randomUUID().toString();
    private final String requestId = UUID.randomUUID().toString();
    private final ApiKeyContext key = new ApiKeyContext(keyId, null, null, BUDGET);
    private final RedisQuotaAdapter quota = quotaOn(server.redis);

    @BeforeAll
    static void startRedis() {
        server = RedisServer.start();
    }

    @AfterAll
    static void stopRedis() {
        server.close();
    }

    private static RedisQuotaAdapter quotaOn(StringRedisTemplate redis) {
        return new RedisQuotaAdapter(new RedisTokenBucket(redis), new RedisConcurrencyCap(redis), new RedisMonthlyBudget(redis));
    }

    private void everythingKeptForTheRequestExpires() {
        assertThat(server.redis.delete(server.keys("q:reserved:*" + requestId))).isPositive();
    }

    @Test
    void aRequestThatOutlivesItsReservationKeyIsChargedExactlyItsUsage() {
        quota.checkAndReserve(key, requestId, 101);
        everythingKeptForTheRequestExpires();

        quota.reconcile(keyId, requestId, 18);

        assertThat(server.counted(keyId)).isEqualTo(18);
    }

    @Test
    void aClientThatLeavesAfterThatGetsEverythingBack() {
        quota.checkAndReserve(key, requestId, 101);
        everythingKeptForTheRequestExpires();

        quota.reconcile(keyId, requestId, 0);

        assertThat(server.counted(keyId)).isZero();
    }

    @Test
    void aReservationIsRememberedAsLongAsTheMonthItIsCountedIn() {
        quota.checkAndReserve(key, requestId, 101);

        assertThat(server.keys("q:reserved:*" + requestId)).singleElement()
                .satisfies(reserved -> assertThat(server.redis.getExpire(reserved)).isGreaterThan(Duration.ofDays(39).toSeconds()));
    }

    @Test
    void settlingTwiceChargesOnce() {
        quota.checkAndReserve(key, requestId, 101);

        quota.reconcile(keyId, requestId, 18);
        quota.reconcile(keyId, requestId, 18);

        assertThat(server.counted(keyId)).isEqualTo(18);
    }

    @Test
    void usageOfAKeyWithoutABudgetIsCountedOnceToo() {
        var unlimited = new ApiKeyContext(keyId, null, null, null);
        quota.checkAndReserve(unlimited, requestId, 101);

        quota.reconcile(keyId, requestId, 18);
        quota.reconcile(keyId, requestId, 18);

        assertThat(server.counted(keyId)).isEqualTo(18);
    }

    @Test
    void aCounterCreatedBySettlingExpiresAsWell() {
        quota.checkAndReserve(new ApiKeyContext(keyId, null, null, null), requestId, 101);

        quota.reconcile(keyId, requestId, 18);

        assertThat(server.keys("q:tokens:" + keyId + ":*")).singleElement()
                .satisfies(counter -> assertThat(server.redis.getExpire(counter)).isPositive());
    }

    @Test
    void whatIsKeptOfASettledRequestIsGoneSoon() {
        quota.checkAndReserve(key, requestId, 101);
        quota.reconcile(keyId, requestId, 18);

        assertThat(server.keys("*" + requestId)).allSatisfy(kept ->
                assertThat(server.redis.getExpire(kept)).isBetween(1L, Duration.ofMinutes(10).toSeconds()));
        assertThat(server.keys("q:reserved:*" + requestId)).isEmpty();
    }

    /** A counter that was lost with Redis's memory does not start again below zero. */
    @Test
    void aReservationWhoseCounterIsGoneTooGivesNothingBack() {
        quota.checkAndReserve(key, requestId, 101);
        everythingKeptForTheRequestExpires();
        server.redis.delete(server.keys("q:tokens:" + keyId + ":*"));

        quota.reconcile(keyId, requestId, 18);

        assertThat(server.counted(keyId)).isEqualTo(18);
    }

    /** The client sends a command again, on a new connection, when the old one broke before the answer to it came. */
    @Test
    void aSettlementThatRedisReceivesTwiceIsAppliedOnce() throws Exception {
        try (AnswerLosingProxy proxy = server.proxy()) {
            var through = quotaOn(server.connect("localhost", proxy.port(), Duration.ofSeconds(30)));
            through.checkAndReserve(key, "warm-up", 0);
            through.reconcile(keyId, "warm-up", 0);
            through.checkAndReserve(key, requestId, 101);
            proxy.holdAnswers();
            CompletableFuture<Void> settling = CompletableFuture.runAsync(() -> through.reconcile(keyId, requestId, 18));
            eventually(() -> server.counted(keyId) == 18);

            proxy.loseAnswers();
            settling.get(60, TimeUnit.SECONDS);

            assertThat(server.counted(keyId)).isEqualTo(18);
        }
    }

    @Test
    void aReservationThatRedisReceivesTwiceIsTakenOnce() throws Exception {
        try (AnswerLosingProxy proxy = server.proxy()) {
            var through = quotaOn(server.connect("localhost", proxy.port(), Duration.ofSeconds(30)));
            through.checkAndReserve(key, "warm-up", 0);
            proxy.holdAnswers();
            CompletableFuture<QuotaDecision> reserving = CompletableFuture.supplyAsync(() -> through.checkAndReserve(key, requestId, 101));
            eventually(() -> server.counted(keyId) == 101);

            proxy.loseAnswers();

            assertThat(reserving.get(60, TimeUnit.SECONDS)).isEqualTo(new QuotaDecision.Allowed(requestId, BUDGET - 101, false));
            assertThat(server.counted(keyId)).isEqualTo(101);
        }
    }

    @Test
    void aReservationWhoseAnswerCameTooLateIsRefusedAndGivenBack() throws Exception {
        try (AnswerLosingProxy proxy = server.proxy()) {
            var limited = new ApiKeyContext(keyId, null, 1, BUDGET);
            List<String> failures = new CopyOnWriteArrayList<>();
            var redis = server.connect("localhost", proxy.port(), Duration.ofSeconds(1));
            var through = new RedisQuotaAdapter(new RedisTokenBucket(redis), new RedisConcurrencyCap(redis), new RedisMonthlyBudget(redis), failures::add);
            var unlimited = new ApiKeyContext(keyId, null, null, BUDGET);
            through.checkAndReserve(limited, "warm-up", 0);
            through.reconcile(keyId, "warm-up", 0);
            through.releaseConcurrencySlot(keyId, "warm-up");
            proxy.holdAnswers();

            QuotaDecision decision = through.checkAndReserve(unlimited, requestId, 101);

            assertThat(decision).isEqualTo(new QuotaDecision.Rejected("quota_store_unavailable", 0));
            proxy.deliverAnswers();
            eventually(() -> server.counted(keyId) == 0 && server.keys("q:reserved:*" + requestId).isEmpty());
            assertThat(quota.checkAndReserve(limited, "next", 5)).isInstanceOf(QuotaDecision.Allowed.class);
            assertThat(failures).isEmpty();
        }
    }

    @Test
    void theSlotOfARequestRefusedForWantOfAnAnswerIsFreedLongBeforeItsDeadline() throws Exception {
        try (AnswerLosingProxy proxy = server.proxy()) {
            var limited = new ApiKeyContext(keyId, null, 1, null);
            var through = quotaOn(server.connect("localhost", proxy.port(), Duration.ofSeconds(1)));
            through.checkAndReserve(limited, "warm-up", 0);
            through.releaseConcurrencySlot(keyId, "warm-up");
            proxy.holdAnswers();

            assertThat(through.checkAndReserve(limited, requestId, 0)).isEqualTo(new QuotaDecision.Rejected("quota_store_unavailable", 0));
            proxy.deliverAnswers();

            eventually(() -> !server.redis.hasKey("q:slots:{q:conc:" + keyId + "}"));
        }
    }

    @Test
    void aReservationIsStillGivenBackWhenRedisCannotBeReachedAtFirst() throws Exception {
        try (AnswerLosingProxy proxy = server.proxy()) {
            List<String> failures = new CopyOnWriteArrayList<>();
            var redis = server.connect("localhost", proxy.port(), Duration.ofSeconds(1));
            var through = new RedisQuotaAdapter(new RedisTokenBucket(redis), new RedisConcurrencyCap(redis), new RedisMonthlyBudget(redis), failures::add);
            through.checkAndReserve(key, "warm-up", 0);
            through.reconcile(keyId, "warm-up", 0);
            proxy.holdAnswers();
            CompletableFuture<QuotaDecision> reserving = CompletableFuture.supplyAsync(() -> through.checkAndReserve(key, requestId, 101));
            eventually(() -> server.counted(keyId) == 101);

            proxy.cutOff();
            assertThat(reserving.get(30, TimeUnit.SECONDS)).isInstanceOf(QuotaDecision.Rejected.class);
            Thread.sleep(1_500);
            assertThat(server.counted(keyId)).as("the first attempt could not reach Redis").isEqualTo(101);
            proxy.reconnect();

            eventually(() -> server.counted(keyId) == 0);
            assertThat(failures).isEmpty();
        }
    }

    /** Whoever settles: the month is the one Redis knows the request from. */
    @Test
    void aGatewayThatDidNotReserveSettlesInTheRightMonthToo() {
        var clock = new MutableClock(Instant.parse("2026-11-30T23:00:00Z"));
        new RedisMonthlyBudget(server.redis, clock).checkAndReserve(keyId, requestId, BUDGET, 101);
        clock.advance(Duration.ofHours(2));

        var other = new RedisMonthlyBudget(server.redis, clock);
        other.reconcile(keyId, requestId, 18);
        other.reconcile(keyId, requestId, 18);

        assertThat(server.redis.opsForValue().get("q:tokens:" + keyId + ":202611")).isEqualTo("18");
        assertThat(server.redis.hasKey("q:tokens:" + keyId + ":202612")).isFalse();
    }

    /** Redis may see the reservation only after it was given up: it sat in the buffers of a connection that had broken. */
    @Test
    void aReservationThatArrivesAfterItWasGivenUpTakesNothing() {
        quota.reconcile(keyId, requestId, 0);

        QuotaDecision late = quota.checkAndReserve(key, requestId, 101);

        assertThat(late).isInstanceOf(QuotaDecision.Rejected.class);
        assertThat(server.counted(keyId)).isZero();
    }

    private static void eventually(BooleanSupplier holds) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!holds.getAsBoolean()) {
            assertThat(System.nanoTime()).as("still waiting").isLessThan(deadline);
            Thread.sleep(20);
        }
    }
}
