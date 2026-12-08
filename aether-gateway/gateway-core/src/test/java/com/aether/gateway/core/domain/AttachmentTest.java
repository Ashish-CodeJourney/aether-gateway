package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AttachmentTest {

    @Test
    void aDataUrlBecomesAnInlineAttachmentWithItsMediaType() {
        var image = Attachment.fromUrl(Attachment.Kind.IMAGE, "data:image/png;base64,iVBORw0KGgo=");

        assertThat(image.isInline()).isTrue();
        assertThat(image.mediaType()).isEqualTo("image/png");
        assertThat(image.data()).isEqualTo("iVBORw0KGgo=");
        assertThat(image.url()).isNull();
    }

    @Test
    void aRemoteUrlStaysAReference() {
        var image = Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.jpg");

        assertThat(image.isInline()).isFalse();
        assertThat(image.url()).isEqualTo("https://example.com/cat.jpg");
        assertThat(image.sizeBytes()).isZero();
    }

    @Test
    void inlineSizeIsTheDecodedByteCount() {
        var document = Attachment.inline(Attachment.Kind.DOCUMENT, "application/pdf", "AAAAAAAA");

        assertThat(document.sizeBytes()).isEqualTo(6);
        assertThat(document.toDataUrl()).isEqualTo("data:application/pdf;base64,AAAAAAAA");
    }

    @Test
    void anAttachmentNeedsEitherDataOrAUrl() {
        assertThatThrownBy(() -> new Attachment(Attachment.Kind.IMAGE, "image/png", null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void inlineDataNeedsAMediaType() {
        assertThatThrownBy(() -> Attachment.inline(Attachment.Kind.IMAGE, null, "AAAA"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aMessageCarriesAttachmentsAlongsideItsText() {
        var image = Attachment.fromUrl(Attachment.Kind.IMAGE, "https://example.com/cat.jpg");
        var message = new ChatMessage("user", "what is this?").withAttachments(List.of(image));

        assertThat(message.content()).isEqualTo("what is this?");
        assertThat(message.attachments()).containsExactly(image);
        assertThat(message.withCacheControl(new CacheControl("ephemeral", null)).attachments()).containsExactly(image);
    }

    @Test
    void aPlainMessageHasNoAttachments() {
        assertThat(new ChatMessage("user", "hi").attachments()).isEmpty();
    }

    @Test
    void aRequestKnowsItsAttachmentsTotalSize() {
        var request = new ChatCompletionRequest("m", List.of(
                new ChatMessage("user", "a").withAttachments(List.of(Attachment.inline(Attachment.Kind.IMAGE, "image/png", "AAAA"))),
                new ChatMessage("user", "b").withAttachments(List.of(Attachment.inline(Attachment.Kind.IMAGE, "image/png", "AAAAAAAA")))),
                false);

        assertThat(Attachment.totalBytes(request)).isEqualTo(9);
        assertThat(Attachment.anyIn(request)).isTrue();
        assertThat(Attachment.anyIn(new ChatCompletionRequest("m", List.of(new ChatMessage("user", "x")), false))).isFalse();
    }
}
