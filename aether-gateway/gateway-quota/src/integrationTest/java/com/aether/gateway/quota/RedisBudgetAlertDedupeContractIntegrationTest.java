package com.aether.gateway.quota;

import com.aether.gateway.core.port.BudgetAlertDedupePort;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class RedisBudgetAlertDedupeContractIntegrationTest extends BudgetAlertDedupeContract {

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
    protected BudgetAlertDedupePort dedupe() {
        return new RedisBudgetAlertDedupe(template);
    }

    @Test
    void markersExpireAfterTheMonthIsOverSoRedisDoesNotGrowForever() {
        new RedisBudgetAlertDedupe(template).markFired("ttl-key", YearMonth.of(2026, 11), "usage-50");

        Long ttl = template.getExpire("q:alert:ttl-key:202611:usage-50");
        assertThat(ttl).isPositive();
    }
}
