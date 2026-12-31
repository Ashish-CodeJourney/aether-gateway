package com.aether.gateway.quota;

import com.aether.gateway.core.port.CustomerSpendPort;
import com.aether.gateway.quota.inmemory.MutableClock;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** On a node that refuses a script whose keys are not all in one hash slot. */
class RedisCustomerSpendOverTimeIntegrationTest extends CustomerSpendOverTimeContract {

    private static RedisServer server;

    private final MutableClock clock = new MutableClock(START);
    private final RedisCustomerSpend spend = new RedisCustomerSpend(server.redis, LEASE, clock);

    @BeforeAll
    static void startRedis() {
        server = RedisServer.startCluster();
    }

    @AfterAll
    static void stopRedis() {
        server.close();
    }

    @Override
    protected CustomerSpendPort spend() {
        return spend;
    }

    /** Holds live by the clock of Redis, which cannot be moved: their deadlines come nearer instead. */
    @Override
    protected void pass(Duration time) {
        clock.advance(time);
        server.keys("cb:{" + keyId + ":*:reserved").forEach(holds -> server.redis.opsForHash().entries(holds).forEach((requestId, value) -> {
            String[] parts = value.toString().split(":");
            server.redis.opsForHash().put(holds, requestId, parts[0] + ":" + (Long.parseLong(parts[1]) - time.toSeconds()));
        }));
    }

    @Test
    void whatAnOlderGatewayHoldsCountsDuringARollingUpgrade() {
        String holds = "cb:{" + keyId + ":" + CUSTOMER + "}:202611:reserved";
        server.redis.opsForHash().put(holds, "old", "600000:" + (Instant.now().getEpochSecond() + 300));

        assertThat(admits("new", "0.60")).isFalse();
        assertThat(admits("new", "0.40")).isTrue();
        assertThat(server.redis.opsForHash().get(holds, "new").toString()).as("and it reads ours").matches("400000:\\d{10}");
    }

    @Test
    void aCostThatRedisReceivesTwiceIsChargedOnce() throws Exception {
        try (AnswerLosingProxy proxy = server.proxy()) {
            var through = new RedisCustomerSpend(server.connect("localhost", proxy.port(), Duration.ofSeconds(30)), LEASE, clock);
            through.charge(keyId, "warm-up", BigDecimal.ONE);
            proxy.holdAnswers();
            CompletableFuture<Void> charging = CompletableFuture.runAsync(() -> through.charge(keyId, CUSTOMER, new BigDecimal("0.30")));
            while (spend.spentThisMonth(keyId, CUSTOMER).signum() == 0) {
                Thread.sleep(20);
            }

            proxy.loseAnswers();
            charging.get(60, TimeUnit.SECONDS);

            assertThat(spend.spentThisMonth(keyId, CUSTOMER)).isEqualByComparingTo("0.30");
        }
    }

    @Test
    void twoEqualCostsAreTwoCosts() {
        spend.charge(keyId, CUSTOMER, new BigDecimal("0.30"));
        spend.charge(keyId, CUSTOMER, new BigDecimal("0.30"));

        assertThat(spend.spentThisMonth(keyId, CUSTOMER)).isEqualByComparingTo("0.60");
    }

    @Test
    void whatTheRequestsOfACustomerHoldIsRenewedInOneRoundTrip() {
        var streams = IntStream.range(0, 200).mapToObj(i -> keyId + "-" + i).toList();
        streams.forEach(stream -> admits(stream, "0.001"));
        spend.renew(streams.getFirst());
        long before = server.scriptsRun();

        spend.renewAll(streams);

        assertThat(server.scriptsRun() - before).isEqualTo(1);
    }
}
