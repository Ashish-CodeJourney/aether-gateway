package com.aether.gateway.mockprovider.web;

import com.aether.gateway.mockprovider.MockControls;
import com.aether.gateway.mockprovider.MockFailure;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

/** The status and headers of an injected failure, the same for every endpoint. */
final class MockFailureResponse {

    static final String RETRY_AFTER_CONTROL = "X-Mock-Retry-After";

    private MockFailureResponse() {
    }

    static ResponseEntity.BodyBuilder of(MockFailure failure, MockControls controls) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(failure.httpStatus());
        return controls.retryAfter() == null ? response : response.header(HttpHeaders.RETRY_AFTER, controls.retryAfter());
    }
}
