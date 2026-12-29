package com.aether.gateway.mockprovider.web;

import com.aether.gateway.mockprovider.ActiveStreamTracker;
import com.aether.gateway.mockprovider.DefaultControlsHolder;
import com.aether.gateway.mockprovider.MockControls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The failures a provider reports under a 200, and any status it can answer with. */
class MockFailureEdgeCasesTest {

    private static final String CHAT = "{\"model\": \"m\", \"messages\": [{\"role\": \"user\", \"content\": \"hi\"}]}";
    private static final String STREAM = "{\"model\": \"m\", \"stream\": true, \"messages\": [{\"role\": \"user\", \"content\": \"hi\"}]}";

    private final DefaultControlsHolder defaults = new DefaultControlsHolder();
    private final WebTestClient client = WebTestClient.bindToController(new MockChatController(defaults, new ActiveStreamTracker())).build();

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 499, 520})
    void answersWithAnyErrorStatus(int status) {
        failWith(String.valueOf(status), null);

        post(CHAT).expectStatus().isEqualTo(status);
    }

    @Test
    void reportsAnErrorInPlaceOfAnAnswerOrOfTheFirstChunk() {
        failWith("stream_error", null);

        assertThat(post(CHAT).expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody()).contains("\"error\"");
        assertThat(events()).singleElement().asString().contains("\"error\"");
    }

    @Test
    void sendsSomeChunksBeforeTheError() {
        failWith("stream_error", 2);

        assertThat(events()).hasSize(3).last().asString().contains("\"error\"", "503");
    }

    @Test
    void endsAnAnswerThatItsFilterBlocked() {
        failWith("content_filter", 1);

        assertThat(post(CHAT).expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody()).contains("content_filter");
        assertThat(events()).hasSize(3).last().isEqualTo("[DONE]");
        assertThat(events().get(1)).contains("\"finish_reason\":\"content_filter\"");
    }

    private void failWith(String mode, Integer truncateAt) {
        defaults.set(new MockControls(null, mode, null, null, truncateAt, null));
    }

    private List<String> events() {
        return post(STREAM).expectStatus().isOk().returnResult(String.class).getResponseBody().collectList().block();
    }

    private WebTestClient.ResponseSpec post(String body) {
        return client.post().uri("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }
}
