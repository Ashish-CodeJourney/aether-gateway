package com.aether.gateway.live;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SecretScrubberTest {

    @Test
    void replaces_every_occurrence_of_a_secret() {
        var scrubber = SecretScrubber.of(List.of("sk-live-abc123"));

        assertThat(scrubber.scrub("401 for key sk-live-abc123 (sk-live-abc123)")).isEqualTo("401 for key *** (***)");
    }

    @Test
    void replaces_a_secret_that_was_url_encoded_into_a_query_string() {
        var scrubber = SecretScrubber.of(List.of("key/with+chars="));

        assertThat(scrubber.scrub("GET https://example.com/v1?key=key%2Fwith%2Bchars%3D failed"))
                .doesNotContain("key%2Fwith%2Bchars%3D")
                .contains("***");
    }

    @Test
    void replaces_each_line_of_a_multi_line_secret_such_as_a_service_account_key() {
        String serviceAccount = "{\n  \"private_key_id\": \"0123456789abcdef0123\",\n  \"client_email\": \"live@example.iam.gserviceaccount.com\"\n}";
        var scrubber = SecretScrubber.of(List.of(serviceAccount));

        assertThat(scrubber.scrub("could not parse \"private_key_id\": \"0123456789abcdef0123\","))
                .doesNotContain("0123456789abcdef0123");
    }

    @Test
    void replaces_the_values_inside_a_service_account_key_stored_on_one_line() {
        String serviceAccount = "{\"private_key_id\":\"0123456789abcdef0123\",\"private_key\":\"-----BEGIN PRIVATE KEY-----\\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASC\\n-----END PRIVATE KEY-----\\n\"}";
        var scrubber = SecretScrubber.of(List.of(serviceAccount));

        assertThat(scrubber.scrub("key id 0123456789abcdef0123 rejected; key body MIIEvQIBADANBgkqhkiG9w0BAQEFAASC"))
                .isEqualTo("key id *** rejected; key body ***");
    }

    @Test
    void masks_bearer_tokens_and_key_query_parameters_it_was_never_told_about() {
        var scrubber = SecretScrubber.of(List.of());

        assertThat(scrubber.scrub("Authorization: Bearer ya29.minted-at-runtime rejected"))
                .isEqualTo("Authorization: Bearer *** rejected");
        assertThat(scrubber.scrub("POST https://host/v1beta/models/m:generateContent?key=AIzaSyRuntime&alt=sse"))
                .isEqualTo("POST https://host/v1beta/models/m:generateContent?key=***&alt=sse");
    }

    @Test
    void leaves_text_without_secrets_alone_and_ignores_blank_secrets() {
        var scrubber = SecretScrubber.of(List.of("", "  "));

        assertThat(scrubber.scrub("model not found")).isEqualTo("model not found");
        assertThat(scrubber.scrub(null)).isEmpty();
    }
}
