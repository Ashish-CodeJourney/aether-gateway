package com.aether.gateway.proxy.web;

import com.aether.gateway.core.domain.RetryAfter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

import java.time.Duration;
import java.util.Optional;

/** Passes on how long the providers of a failed request asked to be left alone. */
final class RetryAfterHeader {

    private RetryAfterHeader() {
    }

    static void add(ResponseEntity.BodyBuilder response, Optional<Duration> retryAfter) {
        retryAfter.ifPresent(wait -> response.header(HttpHeaders.RETRY_AFTER, String.valueOf(RetryAfter.headerValue(wait))));
    }
}
