package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContentNotSupportedExceptionTest {

    @Test
    void namesTheProviderAndTheRefusedContentAsANonRetryable400() {
        var error = ContentNotSupportedException.asProviderError("ollama-local", "document attachments");

        assertThat(error.errorCode()).isEqualTo("content_not_supported");
        assertThat(error.httpStatus()).isEqualTo(400);
        assertThat(error.retryable()).isFalse();
        assertThat(error.message()).contains("ollama-local").contains("document attachments");
    }

    @Test
    void theStreamingFormCarriesTheSameMessage() {
        var exception = new ContentNotSupportedException("ollama-local", "image urls");

        assertThat(exception).isInstanceOf(IllegalArgumentException.class);
        assertThat(exception.getMessage()).isEqualTo(ContentNotSupportedException.messageFor("ollama-local", "image urls"));
    }
}
