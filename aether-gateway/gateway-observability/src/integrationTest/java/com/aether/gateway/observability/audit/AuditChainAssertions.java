package com.aether.gateway.observability.audit;

import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.core.domain.audit.RequestContent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

final class AuditChainAssertions {

    static final List<Instant> HOURS = List.of(
            Instant.parse("2026-12-08T09:05:00Z"), Instant.parse("2026-12-08T10:05:00Z"), Instant.parse("2026-12-08T11:05:00Z"));

    @FunctionalInterface
    interface Reader {
        byte[] read(String key) throws Exception;
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private AuditChainAssertions() {
    }

    static void exportThreeHours(ObjectStore store, String prefix) {
        BufferedAuditExporter exporter = new BufferedAuditExporter(store,
                new BufferedAuditExporter.Settings(prefix, 1000, 100, 3, Duration.ofMillis(100), Duration.ofMillis(50), BodyCapture.NONE),
                Clock.fixed(Instant.parse("2026-12-08T09:00:00Z"), ZoneOffset.UTC), Thread::sleep, new SimpleMeterRegistry());
        HOURS.forEach(hour -> IntStream.range(0, 5).forEach(n ->
                exporter.export(entry(hour.plusSeconds(n), n), new RequestContent("user: secret prompt", "assistant: reply"))));
        exporter.close();
    }

    static List<String> expectedKeys(String prefix) {
        return List.of(
                prefix + "/2026/12/08/09/0000000001.jsonl",
                prefix + "/2026/12/08/10/0000000002.jsonl",
                prefix + "/2026/12/08/11/0000000003.jsonl");
    }

    static void assertValidChain(List<String> keys, Reader reader) throws Exception {
        String previous = AuditChain.GENESIS;
        for (String key : keys) {
            byte[] body = reader.read(key);
            List<String> lines = new String(body, StandardCharsets.UTF_8).lines().toList();
            JsonNode header = JSON.readTree(lines.getFirst());
            JsonNode trailer = JSON.readTree(lines.getLast());
            byte[] covered = Arrays.copyOf(body, body.length - lines.getLast().getBytes(StandardCharsets.UTF_8).length - 1);

            assertThat(header.get("previousSha256").asString()).isEqualTo(previous);
            assertThat(lines).hasSize(7);
            assertThat(trailer.get("records").asInt()).isEqualTo(5);
            assertThat(trailer.get("sha256").asString()).isEqualTo(sha256(covered));
            assertThat(new String(body, StandardCharsets.UTF_8)).doesNotContain("secret prompt");
            previous = trailer.get("sha256").asString();
        }
    }

    static String sha256(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static RequestLogEntry entry(Instant at, int n) {
        return new RequestLogEntry(
                UUID.randomUUID(), UUID.fromString("11111111-1111-1111-1111-111111111111"), null, "chat-default", "openai",
                "gpt-4o-mini", null, null, false, "MISS", null, n, n, new BigDecimal("0.001"), BigDecimal.ZERO,
                10, 20, 1, List.of("openai"), "OK", null, at, null, List.of());
    }
}
