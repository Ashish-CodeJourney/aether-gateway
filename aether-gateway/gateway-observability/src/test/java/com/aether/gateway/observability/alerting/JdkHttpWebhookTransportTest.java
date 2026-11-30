package com.aether.gateway.observability.alerting;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class JdkHttpWebhookTransportTest {

    @Test
    void postsJsonAndReturnsTheResponseStatus() throws Exception {
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(202));
            server.start();

            int status = new JdkHttpWebhookTransport(Duration.ofSeconds(2)).post(server.url("/hook").uri(), "{\"a\":1}");

            var request = server.takeRequest();
            assertThat(status).isEqualTo(202);
            assertThat(request.getMethod()).isEqualTo("POST");
            assertThat(request.getHeader("Content-Type")).startsWith("application/json");
            assertThat(request.getBody().readUtf8()).isEqualTo("{\"a\":1}");
        }
    }

    @Test
    void neverFollowsRedirectsSoTheSsrfCheckCannotBeBypassed() throws Exception {
        try (var server = new MockWebServer()) {
            server.enqueue(new MockResponse().setResponseCode(302).setHeader("Location", "http://169.254.169.254/"));
            server.start();

            int status = new JdkHttpWebhookTransport(Duration.ofSeconds(2)).post(server.url("/hook").uri(), "{}");

            assertThat(status).isEqualTo(302);
            assertThat(server.getRequestCount()).isEqualTo(1);
        }
    }
}
