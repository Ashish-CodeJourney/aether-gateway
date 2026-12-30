package com.aether.gateway.quota;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.port.QuotaPort;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The quota contract with a cluster client, on one node in cluster mode. It
 * proves that the keys of every script are in one hash slot, and named to
 * it: the node refuses a script otherwise. It says nothing about several
 * nodes: no command is redirected from one to another, and none fails over.
 */
class RedisHashSlotsIntegrationTest extends QuotaContract {

    private static RedisServer node;
    private static RedisQuotaAdapter adapter;

    @BeforeAll
    static void startRedis() {
        node = RedisServer.startCluster();
        StringRedisTemplate redis = node.connectAsToACluster();
        adapter = new RedisQuotaAdapter(new RedisTokenBucket(redis), new RedisConcurrencyCap(redis), new RedisMonthlyBudget(redis));
        adapter.checkAndReserve(new ApiKeyContext("warm-up", 1, 1, 1L), "warm-up", 1);
    }

    @AfterAll
    static void stopRedis() {
        node.close();
    }

    @Override
    protected QuotaPort quota() {
        return adapter;
    }

    @Test
    void theNodeRefusesAScriptWhoseKeysAreInTwoHashSlots() {
        assertThat(node.cli("eval", "return redis.call('MGET', KEYS[1], KEYS[2])", "2", "a", "b")).contains("CROSSSLOT");
    }

    @Test
    void slotsAreRenewed() {
        adapter.checkAndReserve(new ApiKeyContext("renewing", null, 2, null), "r1", 1);

        adapter.renewConcurrencySlots("renewing", List.of("r1", "r2"));

        assertThat(node.redis.opsForZSet().range("q:slots:{q:conc:renewing}", 0, -1)).containsExactly("r1");
    }
}
