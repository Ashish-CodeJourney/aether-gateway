package com.aether.gateway.observability.audit;

import com.aether.gateway.core.domain.audit.AuditRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AuditJsonTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static AuditRecord record(String prompt, String response) {
        return new AuditRecord(
                UUID.fromString("22222222-2222-2222-2222-222222222222"), Instant.parse("2026-12-08T10:15:30Z"),
                UUID.fromString("11111111-1111-1111-1111-111111111111"), "chat-default", "openai", "gpt-4o-mini",
                true, "MISS", 12, 34, new BigDecimal("0.0012"), BigDecimal.ZERO, 120, 2, List.of("groq", "openai"),
                "OK", null, "session-7", prompt, response);
    }

    @Test
    void rendersOneSingleLineJsonObjectWithTheRequestMetadata() {
        String line = AuditJson.line(record(null, null));
        JsonNode node = JSON.readTree(line);

        assertThat(line).doesNotContain("\n");
        assertThat(node.get("type").asString()).isEqualTo("request");
        assertThat(node.get("id").asString()).isEqualTo("22222222-2222-2222-2222-222222222222");
        assertThat(node.get("timestamp").asString()).isEqualTo("2026-12-08T10:15:30Z");
        assertThat(node.get("apiKeyId").asString()).isEqualTo("11111111-1111-1111-1111-111111111111");
        assertThat(node.get("route").asString()).isEqualTo("chat-default");
        assertThat(node.get("provider").asString()).isEqualTo("openai");
        assertThat(node.get("model").asString()).isEqualTo("gpt-4o-mini");
        assertThat(node.get("streamed").asBoolean()).isTrue();
        assertThat(node.get("cacheStatus").asString()).isEqualTo("MISS");
        assertThat(node.get("inputTokens").asInt()).isEqualTo(12);
        assertThat(node.get("outputTokens").asInt()).isEqualTo(34);
        assertThat(node.get("costUsd").decimalValue()).isEqualByComparingTo("0.0012");
        assertThat(node.get("status").asString()).isEqualTo("OK");
        assertThat(node.get("sessionId").asString()).isEqualTo("session-7");
        assertThat(node.get("attemptCount").asInt()).isEqualTo(2);
        assertThat(node.get("failoverChain").toString()).isEqualTo("[\"groq\",\"openai\"]");
    }

    @Test
    void omitsBodiesThatWereNotCaptured() {
        JsonNode node = JSON.readTree(AuditJson.line(record(null, null)));

        assertThat(node.has("prompt")).isFalse();
        assertThat(node.has("response")).isFalse();
    }

    @Test
    void includesCapturedBodies() {
        JsonNode node = JSON.readTree(AuditJson.line(record("user: [EMAIL_1]\nsecond line", "assistant: ok")));

        assertThat(node.get("prompt").asString()).isEqualTo("user: [EMAIL_1]\nsecond line");
        assertThat(node.get("response").asString()).isEqualTo("assistant: ok");
    }
}
