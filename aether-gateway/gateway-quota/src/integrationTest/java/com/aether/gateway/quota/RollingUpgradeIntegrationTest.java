package com.aether.gateway.quota;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.time.Duration;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** This version and 1.6.0, whose own scripts run here, serve the same key of one Redis for as long as a rollout takes. */
class RollingUpgradeIntegrationTest {

    private static final int LIMIT = 3;

    private static RedisServer server;

    private final String keyId = UUID.randomUUID().toString();
    private final ApiKeyContext limited = new ApiKeyContext(keyId, null, LIMIT, null);
    private final ApiKeyContext budgeted = new ApiKeyContext(keyId, null, null, 1_000L);
    private final RedisQuotaAdapter newer = new RedisQuotaAdapter(
            new RedisTokenBucket(server.redis), new RedisConcurrencyCap(server.redis), new RedisMonthlyBudget(server.redis));

    @BeforeAll
    static void startRedis() {
        server = RedisServer.start();
    }

    @AfterAll
    static void stopRedis() {
        server.close();
    }

    private static <T> T older(String script, Class<T> result, List<String> keys, Object... arguments) {
        DefaultRedisScript<T> loaded = new DefaultRedisScript<>();
        loaded.setLocation(new ClassPathResource("lua-1.6/" + script));
        loaded.setResultType(result);
        return server.redis.execute(loaded, keys, arguments);
    }

    private boolean olderAdmits(String requestId) {
        return older("concurrency_acquire.lua", Long.class, List.of("q:conc:" + keyId), String.valueOf(LIMIT), requestId, "300") == 1L;
    }

    private boolean newerAdmits(String requestId) {
        return newer.checkAndReserve(limited, requestId, 1) instanceof QuotaDecision.Allowed;
    }

    private String counter() {
        return "q:tokens:" + keyId + ":" + DateTimeFormatter.ofPattern("yyyyMM").format(YearMonth.now(ZoneOffset.UTC));
    }

    @Test
    void atWorstEachKindOfGatewayFillsTheLimitOnce() {
        long admittedByNewer = IntStream.range(0, 10).filter(i -> newerAdmits("new-" + i)).count();
        long admittedByOlder = IntStream.range(0, 10).filter(i -> olderAdmits("old-" + i)).count();

        assertThat(admittedByNewer).isEqualTo(LIMIT);
        assertThat(admittedByOlder).as("it does not see the slots of newer gateways").isEqualTo(LIMIT);
        assertThat(newerAdmits("one-more")).isFalse();
    }

    @Test
    void newerGatewaysStayWithinTheLimitTheOlderOnesLeave() {
        olderAdmits("old-1");
        olderAdmits("old-2");

        assertThat(IntStream.range(0, 10).filter(i -> newerAdmits("new-" + i)).count()).isEqualTo(LIMIT - 2);
    }

    @Test
    void whatOlderGatewaysLeakedIsGoneOnceTheirKeyExpires() {
        IntStream.range(0, LIMIT).forEach(i -> olderAdmits("leaked-" + i));
        assertThat(newerAdmits("refused")).isFalse();
        assertThat(server.redis.getExpire("q:conc:" + keyId)).isBetween(1L, 300L);

        server.redis.expire("q:conc:" + keyId, Duration.ZERO);

        assertThat(IntStream.range(0, 10).filter(i -> newerAdmits("new-" + i)).count()).isEqualTo(LIMIT);
    }

    @Test
    void bothCountTokensInTheSameMonth() {
        older("budget_reserve.lua", List.class, List.of(counter(), "q:reserved:old"), "1000", "300", "300", "3456000");
        newer.checkAndReserve(budgeted, "new", 200);
        assertThat(server.counted(keyId)).isEqualTo(500);

        older("budget_reconcile.lua", Long.class, List.of(counter(), "q:reserved:old"), "30");
        newer.reconcile(keyId, "new", 20);

        assertThat(server.counted(keyId)).isEqualTo(50);
    }
}
