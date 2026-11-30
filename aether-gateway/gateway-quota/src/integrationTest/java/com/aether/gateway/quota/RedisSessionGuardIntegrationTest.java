package com.aether.gateway.quota;

import com.aether.gateway.core.domain.SessionAdmission;
import com.aether.gateway.core.domain.SessionId;
import com.aether.gateway.core.domain.SessionLimits;
import com.aether.gateway.core.domain.SessionRejection;
import com.aether.gateway.core.port.SessionGuardPort;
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

class RedisSessionGuardIntegrationTest extends SessionGuardContract {

    private static GenericContainer<?> redis;
    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate template;
    private static RedisSessionGuard sessionGuard;

    @BeforeAll
    static void startRedis() {
        redis = new GenericContainer<>(DockerImageName.parse("redis:8")).withExposedPorts(6379);
        redis.start();
        connectionFactory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379)));
        connectionFactory.afterPropertiesSet();
        template = new StringRedisTemplate(connectionFactory);
        template.afterPropertiesSet();
        sessionGuard = new RedisSessionGuard(template);
    }

    @AfterAll
    static void stopRedis() {
        connectionFactory.destroy();
        redis.stop();
    }

    @Override
    protected SessionGuardPort guard() {
        return sessionGuard;
    }

    @Test
    void totalsLiveInOneHashPerKeyAndSessionWithAnIdleTtl() {
        sessionGuard.admit("key-a", new SessionId("layout"), SessionLimits.NONE);
        sessionGuard.recordUsage("key-a", new SessionId("layout"), 7, new BigDecimal("0.000123"));

        assertThat(template.<String, String>opsForHash().entries("sess:key-a:layout"))
                .containsEntry("turns", "1")
                .containsEntry("tokens", "7")
                .containsEntry("cost_micros", "123");
        assertThat(template.getExpire("sess:key-a:layout")).isBetween(86_000L, 86_400L);
    }

    @Test
    void aStoreOutageFailsClosed() {
        var outage = new GenericContainer<>(DockerImageName.parse("redis:8")).withExposedPorts(6379);
        outage.start();
        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(outage.getHost(), outage.getMappedPort(6379)));
        factory.afterPropertiesSet();
        var outageTemplate = new StringRedisTemplate(factory);
        outageTemplate.afterPropertiesSet();
        var guardDuringOutage = new RedisSessionGuard(outageTemplate);
        outage.stop();

        try {
            SessionAdmission admission = guardDuringOutage.admit("k", new SessionId("s"), SessionLimits.NONE);

            assertThat(admission).isInstanceOfSatisfying(SessionAdmission.Rejected.class,
                    rejected -> assertThat(rejected.reason()).isEqualTo(SessionRejection.STORE_UNAVAILABLE));
            assertThat(guardDuringOutage.recordUsage("k", new SessionId("s"), 1, BigDecimal.ONE)).isEmpty();
        } finally {
            factory.destroy();
        }
    }
}
