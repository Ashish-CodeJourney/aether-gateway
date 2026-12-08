package com.aether.gateway.core.domain.audit;

import com.aether.gateway.core.domain.RequestLogEntry;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AuditRecordsTest {

    private static final UUID KEY = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static RequestLogEntry entry() {
        return new RequestLogEntry(
                UUID.fromString("22222222-2222-2222-2222-222222222222"), KEY, null, "chat-default", "openai", "gpt-4o-mini",
                null, null, false, "MISS", null, 12, 34, new BigDecimal("0.0012"), BigDecimal.ZERO,
                40, 120, 2, List.of("groq", "openai"), "OK", null, Instant.parse("2026-12-08T10:15:30Z"),
                "session-7", List.of());
    }

    private static RequestContent content() {
        return new RequestContent("user: mail jane@corp.io please", "assistant: sent to jane@corp.io");
    }

    @Test
    void carriesRequestMetadata() {
        AuditRecord record = AuditRecords.of(entry(), content(), BodyCapture.NONE);

        assertThat(record.id()).isEqualTo(UUID.fromString("22222222-2222-2222-2222-222222222222"));
        assertThat(record.timestamp()).isEqualTo(Instant.parse("2026-12-08T10:15:30Z"));
        assertThat(record.apiKeyId()).isEqualTo(KEY);
        assertThat(record.route()).isEqualTo("chat-default");
        assertThat(record.provider()).isEqualTo("openai");
        assertThat(record.model()).isEqualTo("gpt-4o-mini");
        assertThat(record.streamed()).isFalse();
        assertThat(record.inputTokens()).isEqualTo(12);
        assertThat(record.outputTokens()).isEqualTo(34);
        assertThat(record.costUsd()).isEqualByComparingTo("0.0012");
        assertThat(record.savedUsd()).isEqualByComparingTo("0");
        assertThat(record.totalMs()).isEqualTo(120);
        assertThat(record.status()).isEqualTo("OK");
        assertThat(record.errorCode()).isNull();
        assertThat(record.sessionId()).isEqualTo("session-7");
        assertThat(record.cacheStatus()).isEqualTo("MISS");
        assertThat(record.attemptCount()).isEqualTo(2);
        assertThat(record.failoverChain()).containsExactly("groq", "openai");
    }

    @Test
    void leavesBodiesOutWhenCaptureIsOffForTheKey() {
        AuditRecord record = AuditRecords.of(entry(), content(), new BodyCapture(Set.of("someone-else")));

        assertThat(record.prompt()).isNull();
        assertThat(record.response()).isNull();
    }

    @Test
    void capturesBodiesInRedactedPlaceholderFormWhenEnabledForTheKey() {
        AuditRecord record = AuditRecords.of(entry(), content(), new BodyCapture(Set.of(KEY.toString())));

        assertThat(record.prompt()).isEqualTo("user: mail [EMAIL_1] please");
        assertThat(record.response()).isEqualTo("assistant: sent to [EMAIL_1]");
    }

    @Test
    void capturesOnlyThePromptWhenThereIsNoResponse() {
        AuditRecord record = AuditRecords.of(entry(), new RequestContent("user: hi", null), new BodyCapture(Set.of(KEY.toString())));

        assertThat(record.prompt()).isEqualTo("user: hi");
        assertThat(record.response()).isNull();
    }
}
