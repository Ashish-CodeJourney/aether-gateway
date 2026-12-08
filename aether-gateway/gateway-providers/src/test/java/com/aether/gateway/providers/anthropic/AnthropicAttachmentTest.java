package com.aether.gateway.providers.anthropic;

import com.aether.gateway.core.domain.Attachment;
import com.aether.gateway.core.domain.CacheControl;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class AnthropicAttachmentTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Attachment PNG = Attachment.inline(Attachment.Kind.IMAGE, "image/png", "iVBORw0KGgo=");
    private static final Attachment PDF_URL = Attachment.fromUrl(Attachment.Kind.DOCUMENT, "https://example.com/report.pdf");

    private MockWebServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void stopServer() throws IOException {
        server.shutdown();
    }

    private AnthropicAdapter adapter() {
        return new AnthropicAdapter("anthropic-test", server.url("/v1").toString(), "key", 4096, RestClient.builder(), WebClient.builder());
    }

    private JsonNode sendAndCapture(ChatMessage message) throws InterruptedException {
        server.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("""
                {"id":"msg_1","type":"message","role":"assistant","model":"claude-sonnet-4-5",
                 "content":[{"type":"text","text":"a cat"}],"stop_reason":"end_turn",
                 "usage":{"input_tokens":10,"output_tokens":4}}
                """));
        adapter().invoke(new ChatCompletionRequest("claude-sonnet-4-5", List.of(message), false));
        return JSON.readTree(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8());
    }

    @Test
    void sendsImagesAndDocumentsAsNativeBlocksBeforeTheText() throws InterruptedException {
        JsonNode body = sendAndCapture(new ChatMessage("user", "what is this?").withAttachments(List.of(PNG, PDF_URL)));

        JsonNode content = body.path("messages").get(0).path("content");
        assertThat(content.get(0).path("type").asString()).isEqualTo("image");
        assertThat(content.get(0).path("source").path("type").asString()).isEqualTo("base64");
        assertThat(content.get(0).path("source").path("media_type").asString()).isEqualTo("image/png");
        assertThat(content.get(0).path("source").path("data").asString()).isEqualTo("iVBORw0KGgo=");
        assertThat(content.get(1).path("type").asString()).isEqualTo("document");
        assertThat(content.get(1).path("source").path("type").asString()).isEqualTo("url");
        assertThat(content.get(1).path("source").path("url").asString()).isEqualTo("https://example.com/report.pdf");
        assertThat(content.get(2).path("type").asString()).isEqualTo("text");
        assertThat(content.get(2).path("text").asString()).isEqualTo("what is this?");
    }

    @Test
    void anImageOnlyMessageSendsNoEmptyTextBlock() throws InterruptedException {
        JsonNode body = sendAndCapture(new ChatMessage("user", "").withAttachments(List.of(PNG)));

        JsonNode content = body.path("messages").get(0).path("content");
        assertThat(content).hasSize(1);
        assertThat(content.get(0).path("type").asString()).isEqualTo("image");
    }

    @Test
    void theCacheMarkerStillLandsOnTheLastBlock() throws InterruptedException {
        JsonNode body = sendAndCapture(new ChatMessage("user", "describe")
                .withAttachments(List.of(PNG))
                .withCacheControl(CacheControl.EPHEMERAL));

        JsonNode content = body.path("messages").get(0).path("content");
        assertThat(content.get(0).has("cache_control")).isFalse();
        assertThat(content.get(1).path("cache_control").path("type").asString()).isEqualTo("ephemeral");
    }

    @Test
    void tokenCountingSendsTheSameImageBlocks() throws InterruptedException {
        server.enqueue(new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody("{\"input_tokens\":1500}"));

        var count = adapter().countInputTokens(new ChatCompletionRequest("claude-sonnet-4-5",
                List.of(new ChatMessage("user", "describe").withAttachments(List.of(PNG))), false));

        assertThat(count).hasValue(1500);
        JsonNode content = JSON.readTree(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8()).path("messages").get(0).path("content");
        assertThat(content.get(0).path("type").asString()).isEqualTo("image");
    }
}
