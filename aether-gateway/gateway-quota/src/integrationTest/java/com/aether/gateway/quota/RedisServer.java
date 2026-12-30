package com.aether.gateway.quota;

import org.springframework.data.redis.connection.RedisClusterConfiguration;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.DockerImageName;

import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/** A real Redis for a test class, the clients connected to it, and what the quota tests look up in it. */
final class RedisServer implements AutoCloseable {

    private static final int PORT = 6379;

    private final GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("redis:8")).withExposedPorts(PORT);
    private final List<LettuceConnectionFactory> connections = new CopyOnWriteArrayList<>();
    final StringRedisTemplate redis;

    private RedisServer(String... command) {
        if (command.length > 0) {
            container.withCommand(command);
        }
        container.start();
        redis = connect(container.getHost(), container.getMappedPort(PORT), Duration.ofSeconds(30));
    }

    static RedisServer start() {
        return new RedisServer();
    }

    /** One node that owns every hash slot: it refuses a script whose keys are in two of them, or that touches a key it did not name. */
    static RedisServer startCluster() {
        // Redis asks for this acknowledgement. The bus port is not published: only this machine's containers reach it, for as long as the test runs.
        RedisServer node = new RedisServer("redis-server", "--cluster-enabled", "yes", "--cluster-bus-port-protected-mode", "no");
        node.cli("config", "set", "cluster-announce-ip", InetAddress.getLoopbackAddress().getHostAddress());
        node.cli("config", "set", "cluster-announce-port", String.valueOf(node.container.getMappedPort(PORT)));
        node.cli("cluster", "addslotsrange", "0", "16383");
        while (!node.cli("cluster", "info").contains("cluster_state:ok")) {
            Thread.onSpinWait();
        }
        return node;
    }

    String cli(String... arguments) {
        try {
            String[] command = new String[arguments.length + 1];
            command[0] = "redis-cli";
            System.arraycopy(arguments, 0, command, 1, arguments.length);
            return container.execInContainer(command).getStdout().strip();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    AnswerLosingProxy proxy() {
        return new AnswerLosingProxy(container.getHost(), container.getMappedPort(PORT));
    }

    StringRedisTemplate connect(String host, int port, Duration commandTimeout) {
        return connect(new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port),
                LettuceClientConfiguration.builder().commandTimeout(commandTimeout).build()));
    }

    /** With the client that asks the node which hash slots it has, and sends a command where its keys are. */
    StringRedisTemplate connectAsToACluster() {
        return connect(new LettuceConnectionFactory(
                new RedisClusterConfiguration(List.of(container.getHost() + ":" + container.getMappedPort(PORT)))));
    }

    private StringRedisTemplate connect(LettuceConnectionFactory factory) {
        factory.afterPropertiesSet();
        connections.add(factory);
        var template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        return template;
    }

    Set<String> keys(String pattern) {
        return redis.keys(pattern);
    }

    /** How many scripts Redis was asked to run so far. */
    long scriptsRun() {
        return cli("info", "commandstats").lines().filter(line -> line.startsWith("cmdstat_eval"))
                .mapToLong(line -> Long.parseLong(line.replaceFirst("^[^,]*:calls=(\\d+),.*", "$1"))).sum();
    }

    /** What the monthly counters of a key add up to. */
    long counted(String keyId) {
        return keys("q:tokens:" + keyId + ":*").stream().mapToLong(key -> Long.parseLong(redis.opsForValue().get(key))).sum();
    }

    @Override
    public void close() {
        connections.forEach(LettuceConnectionFactory::destroy);
        container.stop();
    }
}
