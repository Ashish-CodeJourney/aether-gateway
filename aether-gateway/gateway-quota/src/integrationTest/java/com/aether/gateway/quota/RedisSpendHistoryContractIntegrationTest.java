package com.aether.gateway.quota;

import com.aether.gateway.core.port.SpendHistoryPort;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RedisSpendHistoryContractIntegrationTest extends SpendHistoryContract {

    private static GenericContainer<?> redis;
    private static StringRedisTemplate template;

    @BeforeAll
    static void startRedis() {
        redis = new GenericContainer<>(DockerImageName.parse("redis:8")).withExposedPorts(6379);
        redis.start();
        var connectionFactory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379)));
        connectionFactory.afterPropertiesSet();
        template = new StringRedisTemplate(connectionFactory);
        template.afterPropertiesSet();
    }

    @AfterAll
    static void stopRedis() {
        redis.stop();
    }

    @Override
    protected SpendHistoryPort history(long fineRetention, long coarseRetention) {
        return new RedisSpendHistory(template, fineRetention, coarseRetention, Duration.ofSeconds(10));
    }

    @Override
    protected SpendHistoryPort sharedPeer(long retentionBuckets) {
        return history(retentionBuckets);
    }

    @Test
    void spendExpiresAfterTheRetentionSoRedisDoesNotGrowForever() {
        new RedisSpendHistory(template, 6, 2, Duration.ofSeconds(10)).add("ttl-key", 100, new BigDecimal("1"));

        Long ttl = template.getExpire("spend:ttl-key");
        assertThat(ttl).isPositive().isLessThanOrEqualTo(60);
    }
}
