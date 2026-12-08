package com.aether.gateway.mockprovider.web;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.BodyInserters;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MockBatchControllerTest {

    private static final String INPUT = """
            {"custom_id":"a","method":"POST","url":"/v1/chat/completions","body":{"model":"mock","messages":[{"role":"user","content":"hi"}]}}
            {"custom_id":"b","method":"POST","url":"/v1/chat/completions","body":{"model":"mock","messages":[{"role":"user","content":"yo"}]}}
            """;

    private final WebTestClient client = WebTestClient.bindToController(new MockBatchController()).build();

    private String upload() {
        var parts = new MultipartBodyBuilder();
        parts.part("purpose", "batch");
        parts.part("file", INPUT.getBytes(StandardCharsets.UTF_8)).filename("input.jsonl");
        return client.post().uri("/v1/files").body(BodyInserters.fromMultipartData(parts.build())).exchange()
                .expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();
    }

    private String createBatch(String fileId) {
        return client.post().uri("/v1/batches").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("input_file_id", fileId, "endpoint", "/v1/chat/completions", "completion_window", "24h"))
                .exchange()
                .expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody().get("id").toString();
    }

    @Test
    void aBatchCompletesWhenRetrievedWithOneResultPerInputLine() {
        String batchId = createBatch(upload());

        Map<?, ?> batch = client.get().uri("/v1/batches/" + batchId).exchange()
                .expectStatus().isOk()
                .expectBody(Map.class).returnResult().getResponseBody();
        assertThat(batch.get("status")).isEqualTo("completed");
        assertThat(batch.get("request_counts")).isEqualTo(Map.of("total", 2, "completed", 2, "failed", 0));

        String output = client.get().uri("/v1/files/" + batch.get("output_file_id") + "/content").exchange()
                .expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
        assertThat(output.lines()).hasSize(2);
        assertThat(output.lines().findFirst().orElseThrow())
                .contains("\"custom_id\":\"a\"")
                .contains("\"status_code\":200")
                .contains("\"prompt_tokens\":10")
                .contains("\"completion_tokens\":12");
    }

    @Test
    void aBatchCanBeCancelled() {
        String batchId = createBatch(upload());

        client.post().uri("/v1/batches/" + batchId + "/cancel").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("cancelled");
    }

    @Test
    void anUnknownFileOrBatchIsNotFound() {
        client.post().uri("/v1/batches").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("input_file_id", "file-nope", "endpoint", "/v1/chat/completions", "completion_window", "24h"))
                .exchange().expectStatus().isNotFound();
        client.get().uri("/v1/batches/batch_nope").exchange().expectStatus().isNotFound();
    }
}
