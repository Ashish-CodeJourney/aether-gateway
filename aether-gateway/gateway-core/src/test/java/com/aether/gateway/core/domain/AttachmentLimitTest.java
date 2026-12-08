package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AttachmentLimitTest {

    private static ChatCompletionRequest withInlineBytes(int base64Chars) {
        var image = Attachment.inline(Attachment.Kind.IMAGE, "image/png", "A".repeat(base64Chars));
        return new ChatCompletionRequest("m", List.of(new ChatMessage("user", "x").withAttachments(List.of(image))), false);
    }

    @Test
    void aRequestWithinTheLimitPasses() {
        assertThatCode(() -> new AttachmentLimit(6).check(withInlineBytes(8))).doesNotThrowAnyException();
    }

    @Test
    void aRequestOverTheLimitIsRejectedNamingBothSizes() {
        assertThatThrownBy(() -> new AttachmentLimit(5).check(withInlineBytes(8)))
                .isInstanceOf(AttachmentsTooLargeException.class)
                .hasMessageContaining("6")
                .hasMessageContaining("5");
    }

    @Test
    void theLimitMustBePositive() {
        assertThatThrownBy(() -> new AttachmentLimit(0)).isInstanceOf(IllegalArgumentException.class);
    }
}
