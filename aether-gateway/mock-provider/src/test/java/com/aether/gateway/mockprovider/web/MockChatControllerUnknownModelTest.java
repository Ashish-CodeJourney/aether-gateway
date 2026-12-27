package com.aether.gateway.mockprovider.web;

import com.aether.gateway.mockprovider.ActiveStreamTracker;
import com.aether.gateway.mockprovider.DefaultControlsHolder;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * The mock answers any model name, so nothing could exercise a caller's
 * handling of "that model does not exist". A model whose name contains
 * {@code no-such-model} is the one exception: it is refused the way
 * OpenAI refuses an unknown model.
 */
class MockChatControllerUnknownModelTest {

    private final WebTestClient client = WebTestClient
            .bindToController(new MockChatController(new DefaultControlsHolder(), new ActiveStreamTracker()))
            .build();

    private WebTestClient.ResponseSpec chat(String model, boolean stream) {
        return client.post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\": \"" + model + "\", \"stream\": " + stream
                        + ", \"messages\": [{\"role\": \"user\", \"content\": \"hi\"}]}")
                .exchange();
    }

    @Test
    void refusesAModelNamedAsNotExistingWithOpenAisModelNotFoundError() {
        chat("aether-live-no-such-model", false)
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.error.code").isEqualTo("model_not_found")
                .jsonPath("$.error.type").isEqualTo("invalid_request_error")
                .jsonPath("$.error.message").isEqualTo("The model `aether-live-no-such-model` does not exist");
    }

    @Test
    void refusesItWhenStreamingIsRequestedToo() {
        chat("no-such-model", true)
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.error.code").isEqualTo("model_not_found");
    }

    @Test
    void stillAnswersEveryOtherModelName() {
        chat("any-model-at-all", false)
                .expectStatus().isOk()
                .expectBody().jsonPath("$.choices[0].message.content").isEqualTo("Mock response for model any-model-at-all");
    }
}
