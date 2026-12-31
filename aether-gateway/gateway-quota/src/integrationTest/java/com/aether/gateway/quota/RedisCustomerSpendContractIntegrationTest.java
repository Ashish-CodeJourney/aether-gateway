package com.aether.gateway.quota;

import com.aether.gateway.core.port.CustomerSpendPort;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class RedisCustomerSpendContractIntegrationTest extends CustomerSpendContract {

    private static GenericContainer<?> redis;
    private static StringRedisTemplate template;
    private static RedisCustomerSpend spend;

    @BeforeAll
    static void startRedis() {
        redis = new GenericContainer<>(DockerImageName.parse("redis:8")).withExposedPorts(6379);
        redis.start();
        var connectionFactory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379)));
        connectionFactory.afterPropertiesSet();
        template = new StringRedisTemplate(connectionFactory);
        template.afterPropertiesSet();
        spend = new RedisCustomerSpend(template);
    }

    @AfterAll
    static void stopRedis() {
        redis.stop();
    }

    @Override
    protected CustomerSpendPort spend() {
        return spend;
    }

    @Test
    void monthlyCountersExpireSoRedisDoesNotGrowForever() {
        new RedisCustomerSpend(template).charge("ttl-key", "acme", BigDecimal.ONE);

        assertThat(template.keys("cb:{ttl-key:acme}:*"))
                .isNotEmpty()
                .allSatisfy(key -> assertThat(template.getExpire(key)).isPositive());
    }
}
