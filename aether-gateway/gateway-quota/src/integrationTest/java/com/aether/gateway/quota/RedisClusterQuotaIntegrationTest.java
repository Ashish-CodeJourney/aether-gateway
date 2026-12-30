package com.aether.gateway.quota;

import com.aether.gateway.core.port.QuotaPort;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;

/** The quota contract on a node that refuses a script whose keys are not all in one hash slot. */
class RedisClusterQuotaIntegrationTest extends QuotaContract {

    private static RedisServer node;
    private static RedisQuotaAdapter adapter;

    @BeforeAll
    static void startRedis() {
        node = RedisServer.startCluster();
        adapter = new RedisQuotaAdapter(new RedisTokenBucket(node.redis), new RedisConcurrencyCap(node.redis), new RedisMonthlyBudget(node.redis));
        adapter.checkAndReserve(new com.aether.gateway.core.domain.ApiKeyContext("warm-up", 1, 1, 1L), "warm-up", 1);
    }

    @AfterAll
    static void stopRedis() {
        node.close();
    }

    @Override
    protected QuotaPort quota() {
        return adapter;
    }
}
