package com.aether.gateway.core.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContentNotSupportedTest {

    @Test
    void namesTheProviderAndTheRefusedContentAsANonRetryable400() {
        var error = ContentNotSupported.asProviderError("ollama-local", "document attachments");

        assertThat(error.errorCode()).isEqualTo("content_not_supported");
        assertThat(error.httpStatus()).isEqualTo(400);
        assertThat(error.retryable()).isFalse();
        assertThat(error.message()).contains("ollama-local").contains("document attachments");
    }

    @Test
    void theStreamingFormCarriesTheSameCodeAndMessage() {
        var exception = ContentNotSupported.asStreamError("ollama-local", "image urls");

        assertThat(exception.httpStatus()).isEqualTo(400);
        assertThat(exception.errorCode()).isEqualTo(ContentNotSupported.ERROR_CODE);
        assertThat(exception.retryable()).isFalse();
        assertThat(exception.getMessage()).isEqualTo(ContentNotSupported.messageFor("ollama-local", "image urls"));
    }
}
