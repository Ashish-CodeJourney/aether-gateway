package com.aether.gateway.mockprovider.web;

import com.aether.gateway.mockprovider.ActiveStreamTracker;
import com.aether.gateway.mockprovider.DefaultControlsHolder;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/** Asked to list its parameters, the mock says what reached it, so a test over HTTP can see what a gateway sent. */
class MockChatControllerParametersTest {

    private final WebTestClient client = WebTestClient
            .bindToController(new MockChatController(new DefaultControlsHolder(), new ActiveStreamTracker()))
            .build();

    private void expectReply(String message, String fields, String reply) {
        client.post().uri("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"model\": \"m\", \"messages\": [{\"role\": \"user\", \"content\": \"" + message + "\"}]" + fields + "}")
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.choices[0].message.content").isEqualTo(reply);
    }

    @Test
    void listsWhatItReceivedByNameWhenAsked() {
        expectReply("Please list the parameters you received", ", \"seed\": 7, \"logit_bias\": {\"42\": -100}, \"frequency_penalty\": 0.5",
                "Mock received frequency_penalty=0.5, logit_bias={\"42\":-100}, seed=7");
    }

    @Test
    void saysSoWhenItReceivedNone() {
        expectReply("list the parameters you received", "", "Mock received no parameters");
    }

    @Test
    void answersAsUsualOtherwise() {
        expectReply("hi", ", \"seed\": 7", "Mock response for model m");
    }
}
