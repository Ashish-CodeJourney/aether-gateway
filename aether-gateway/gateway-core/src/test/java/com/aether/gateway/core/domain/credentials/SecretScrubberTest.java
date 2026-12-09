package com.aether.gateway.core.domain.credentials;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SecretScrubberTest {

    @Test
    void commonProviderKeyShapesAreRedacted() {
        List.of(
                "sk-proj-abcdefghijklmnopqrstuvwxyz012345",
                "sk-ant-api03-AbCdEfGhIjKlMnOpQrStUvWxYz0123456789",
                "sk-or-v1-0123456789abcdef0123456789abcdef",
                "AIzaSyA-1234567890abcdefghijklmnopqrstu",
                "AKIAIOSFODNN7EXAMPLE",
                "ASIAIOSFODNN7EXAMPLE",
                "gsk_abcdefghijklmnopqrstuvwxyz0123",
                "xai-abcdefghijklmnopqrstuvwxyz0123",
                "ya29.a0AfH6SMBxyzxyzxyzxyzxyz",
                "aeth_0123456789abcdefghijklmnop"
        ).forEach(secret -> assertThat(SecretScrubber.scrub("upstream refused key " + secret + " today"))
                .as(secret)
                .isEqualTo("upstream refused key [REDACTED] today"));
    }

    @Test
    void bearerTokensAndApiKeyAssignmentsKeepTheirLabel() {
        assertThat(SecretScrubber.scrub("Authorization: Bearer abcdefghijklmnop0123456789"))
                .isEqualTo("Authorization: Bearer [REDACTED]");
        assertThat(SecretScrubber.scrub("{\"x-api-key\":\"custom-secret-value-123\"}"))
                .isEqualTo("{\"x-api-key\":\"[REDACTED]\"}");
        assertThat(SecretScrubber.scrub("api_key=custom-secret-value-123&model=m"))
                .isEqualTo("api_key=[REDACTED]&model=m");
    }

    @Test
    void ordinaryTextIsLeftAlone() {
        String text = "Provider 'openai-main' answered 429 after 1200 ms; task-runner skipped sk-1";

        assertThat(SecretScrubber.scrub(text)).isEqualTo(text);
        assertThat(SecretScrubber.scrub(null)).isNull();
    }
}
