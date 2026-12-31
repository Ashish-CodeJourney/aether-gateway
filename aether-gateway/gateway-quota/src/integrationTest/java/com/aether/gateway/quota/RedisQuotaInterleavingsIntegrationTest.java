package com.aether.gateway.quota;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Two gateways serve one key with many threads. Requests end in every way
 * and order there is, also twice, late, after their reservation key is
 * gone, or never. Whatever happened, the books must be right afterwards.
 */
@Timeout(180)
class RedisQuotaInterleavingsIntegrationTest {

    private static final int THREADS = 16;
    private static final int REQUESTS_PER_THREAD = 60;
    private static final int SLOTS = 9;
    private static final long BUDGET = 40_000;
    private static final Duration LEASE = Duration.ofMinutes(5);

    private static RedisServer server;

    private final String keyId = UUID.randomUUID().toString();
    private final ApiKeyContext key = new ApiKeyContext(keyId, null, SLOTS, BUDGET);
    private final List<RedisQuotaAdapter> gateways = List.of(gateway(), gateway());
    private final AtomicLong settled = new AtomicLong();
    private final Map<String, Long> neverSettled = new ConcurrentHashMap<>();
    private final AtomicInteger running = new AtomicInteger();
    private final Set<String> agedOut = ConcurrentHashMap.newKeySet();

    @BeforeAll
    static void startRedis() {
        server = RedisServer.start();
    }

    @AfterAll
    static void stopRedis() {
        server.close();
    }

    private static RedisQuotaAdapter gateway() {
        return new RedisQuotaAdapter(new RedisTokenBucket(server.redis), new RedisConcurrencyCap(server.redis, LEASE), new RedisMonthlyBudget(server.redis));
    }

    private String slots() {
        return "q:slots:{q:conc:" + keyId + "}";
    }

    @RepeatedTest(5)
    void whateverHappensToRequestsTheBooksAreRight(RepetitionInfo repetition) throws Exception {
        List<Callable<Void>> threads = IntStream.range(0, THREADS).<Callable<Void>>mapToObj(thread -> () -> {
            Random random = new Random(repetition.getCurrentRepetition() * 1_000L + thread);
            for (int request = 0; request < REQUESTS_PER_THREAD; request++) {
                serve(gateways.get(random.nextInt(2)), thread + "-" + request, random);
            }
            return null;
        }).toList();
        try (ExecutorService executor = Executors.newFixedThreadPool(THREADS)) {
            for (Future<Void> thread : executor.invokeAll(threads)) {
                thread.get();
            }
        }

        long outstanding = neverSettled.values().stream().mapToLong(Long::longValue).sum();
        assertThat(server.counted(keyId)).as("what was settled and what is still reserved").isEqualTo(settled.get() + outstanding);
        gateways.getFirst().releaseConcurrencySlot(keyId, "nobody");
        Set<String> slotsLeft = neverSettled.keySet().stream().filter(request -> !agedOut.contains(request)).collect(Collectors.toSet());
        assertThat(server.redis.opsForZSet().range(slots(), 0, -1)).as("the slots of requests that never ended")
                .containsExactlyInAnyOrderElementsOf(slotsLeft);
    }

    private void serve(RedisQuotaAdapter gateway, String requestId, Random random) throws InterruptedException {
        long estimate = random.nextInt(1, 200);
        QuotaDecision decision = gateway.checkAndReserve(key, requestId, estimate);
        if (!(decision instanceof QuotaDecision.Allowed)) {
            return;
        }
        assertThat(running.incrementAndGet()).as("requests in flight").isLessThanOrEqualTo(SLOTS);
        assertThat(server.counted(keyId)).isBetween(0L, BUDGET + 200 * THREADS);
        Thread.sleep(random.nextInt(3));
        long usage = random.nextInt(0, 200);
        switch (random.nextInt(12)) {
            case 0 -> {
                if (neverSettled.size() < 3) {
                    neverSettled.put(requestId, estimate);
                    if (random.nextBoolean()) {
                        ageOutTheSlotOf(requestId);
                    }
                    return;
                }
                end(gateway, requestId, usage);
            }
            case 1, 2 -> {
                server.redis.delete(server.keys("q:reserved:*:" + requestId));
                end(gateway, requestId, usage);
            }
            case 3, 4 -> {
                try (ExecutorService twice = Executors.newFixedThreadPool(2)) {
                    twice.submit(() -> gateway.reconcile(keyId, requestId, usage));
                    twice.submit(() -> gateway.reconcile(keyId, requestId, usage));
                }
                free(gateway, requestId);
                settled.addAndGet(usage);
            }
            case 5 -> {
                gateway.renewConcurrencySlot(keyId, requestId);
                end(gateway, requestId, usage);
                gateway.renewConcurrencySlot(keyId, requestId);
            }
            default -> end(gateway, requestId, usage);
        }
    }

    /** Its gateway was killed: nobody settles it, and its deadline passes. */
    private void ageOutTheSlotOf(String requestId) {
        running.decrementAndGet();
        agedOut.add(requestId);
        server.redis.opsForZSet().incrementScore(slots(), requestId, -LEASE.toMillis() - 1000);
    }

    private void end(RedisQuotaAdapter gateway, String requestId, long usage) {
        gateway.reconcile(keyId, requestId, usage);
        settled.addAndGet(usage);
        free(gateway, requestId);
    }

    private void free(RedisQuotaAdapter gateway, String requestId) {
        running.decrementAndGet();
        gateway.releaseConcurrencySlot(keyId, requestId);
    }
}
