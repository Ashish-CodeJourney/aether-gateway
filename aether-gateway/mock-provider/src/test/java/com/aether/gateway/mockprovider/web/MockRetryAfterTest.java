package com.aether.gateway.mockprovider.web;

import com.aether.gateway.mockprovider.ActiveStreamTracker;
import com.aether.gateway.mockprovider.DefaultControlsHolder;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/** An injected failure can carry a Retry-After, configured for the instance or asked for by one request, sent exactly as written. */
class MockRetryAfterTest {

    private final DefaultControlsHolder defaults = new DefaultControlsHolder();
    private final WebTestClient client = WebTestClient.bindToController(
            new MockChatController(defaults, new ActiveStreamTracker()), new MockEmbeddingsController(defaults),
            new MockConfigController(defaults, new ActiveStreamTracker())).build();

    private static final String CHAT = "{\"model\": \"m\", \"messages\": [{\"role\": \"user\", \"content\": \"hi\"}]}";
    private static final String STREAM = "{\"model\": \"m\", \"stream\": true, \"messages\": [{\"role\": \"user\", \"content\": \"hi\"}]}";
    private static final String EMBEDDING = "{\"model\": \"m\", \"input\": \"hi\"}";

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {"/v1/chat/completions|" + CHAT, "/v1/chat/completions|" + STREAM, "/v1/embeddings|" + EMBEDDING})
    void isSentWithAnInjectedFailureOnly(String path, String body) {
        post("/_mock/config", "{\"fail_mode\": \"429\", \"retry_after\": \"7\"}", null).expectStatus().isOk();
        post(path, body, null).expectStatus().isEqualTo(429).expectHeader().valueEquals("Retry-After", "7");
        post(path, body, "Wed, 21 Oct 2037 07:28:00 GMT").expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "Wed, 21 Oct 2037 07:28:00 GMT");

        post("/_mock/config", "{\"retry_after\": \"7\"}", null).expectStatus().isOk();
        post(path, body, null).expectStatus().isOk().expectHeader().doesNotExist("Retry-After");
    }

    private WebTestClient.ResponseSpec post(String path, String body, String retryAfter) {
        WebTestClient.RequestBodySpec request = client.post().uri(path).contentType(MediaType.APPLICATION_JSON);
        return (retryAfter == null ? request : request.header("X-Mock-Fail", "503").header("X-Mock-Retry-After", retryAfter))
                .bodyValue(body).exchange();
    }
}
