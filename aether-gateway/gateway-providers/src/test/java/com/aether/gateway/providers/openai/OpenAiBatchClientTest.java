package com.aether.gateway.providers.openai;

import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OpenAiBatchClientTest {

    private static final String BATCH_JSON = """
            {"id": "batch_up_1", "object": "batch", "endpoint": "/v1/chat/completions", "status": "%s",
             "input_file_id": "file-up-in", "output_file_id": %s,
             "request_counts": {"total": 3, "completed": 2, "failed": 1}}
            """;

    private final MockWebServer server = started();
    private final BatchCapability batches = new OpenAiCompatibleAdapter(
            "openai", server.url("/v1").toString(), "test-key", RestClient.builder(), WebClient.builder())
            .batches().orElseThrow();

    @AfterEach
    void stop() throws IOException {
        server.shutdown();
    }

    @Test
    void uploadsInputAsABatchPurposeMultipartFileWithBearerAuth() throws InterruptedException {
        server.enqueue(json(200, """
                {"id": "file-up-in", "object": "file", "purpose": "batch"}
                """));

        String fileId = batches.uploadInput("{\"custom_id\":\"a\"}\n".getBytes(StandardCharsets.UTF_8));

        RecordedRequest request = take();
        assertThat(fileId).isEqualTo("file-up-in");
        assertThat(request.getPath()).isEqualTo("/v1/files");
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer test-key");
        assertThat(request.getHeader("Content-Type")).startsWith("multipart/form-data");
        String body = request.getBody().readUtf8();
        assertThat(body).contains("name=\"purpose\"").contains("batch").contains("{\"custom_id\":\"a\"}");
    }

    @Test
    void createsABatchFromTheUploadedFile() throws InterruptedException {
        server.enqueue(json(200, BATCH_JSON.formatted("validating", "null")));

        ProviderBatch batch = batches.create(com.aether.gateway.core.domain.batch.BatchSubmission.ofFile("file-up-in"), "/v1/chat/completions", "24h");

        RecordedRequest request = take();
        assertThat(request.getPath()).isEqualTo("/v1/batches");
        assertThat(request.getBody().readUtf8())
                .contains("\"input_file_id\":\"file-up-in\"")
                .contains("\"endpoint\":\"/v1/chat/completions\"")
                .contains("\"completion_window\":\"24h\"");
        assertThat(batch).isEqualTo(new ProviderBatch("batch_up_1", "validating", null, new BatchCounts(3, 2, 1)));
    }

    @Test
    void retrievesABatchWithItsOutputFile() throws InterruptedException {
        server.enqueue(json(200, BATCH_JSON.formatted("completed", "\"file-up-out\"")));

        ProviderBatch batch = batches.retrieve("batch_up_1");

        assertThat(take().getPath()).isEqualTo("/v1/batches/batch_up_1");
        assertThat(batch.status()).isEqualTo("completed");
        assertThat(batch.outputFileId()).isEqualTo("file-up-out");
    }

    @Test
    void cancelsABatch() throws InterruptedException {
        server.enqueue(json(200, BATCH_JSON.formatted("cancelling", "null")));

        ProviderBatch batch = batches.cancel("batch_up_1");

        RecordedRequest request = take();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getPath()).isEqualTo("/v1/batches/batch_up_1/cancel");
        assertThat(batch.status()).isEqualTo("cancelling");
    }

    @Test
    void resultsCarryTheOutputFileAndItsSummedUsage() throws InterruptedException {
        String output = """
                {"id":"r1","custom_id":"a","response":{"status_code":200,"body":{"usage":{"prompt_tokens":10,"completion_tokens":5}}},"error":null}
                {"id":"r2","custom_id":"b","response":{"status_code":200,"body":{"usage":{"prompt_tokens":7,"completion_tokens":3}}},"error":null}
                {"id":"r3","custom_id":"c","response":null,"error":{"code":"bad","message":"no"}}
                """;
        server.enqueue(new MockResponse().setResponseCode(200).setBody(output));

        BatchResults results = batches.results("file-up-out");

        assertThat(take().getPath()).isEqualTo("/v1/files/file-up-out/content");
        assertThat(new String(results.jsonl(), StandardCharsets.UTF_8)).isEqualTo(output);
        assertThat(results.inputTokens()).isEqualTo(17);
        assertThat(results.outputTokens()).isEqualTo(8);
    }

    @Test
    void aProviderRefusalCarriesItsStatus() {
        server.enqueue(json(404, """
                {"error": {"message": "No such batch", "type": "invalid_request_error"}}
                """));

        assertThatThrownBy(() -> batches.retrieve("nope"))
                .isInstanceOfSatisfying(BatchProviderException.class, e -> assertThat(e.status()).isEqualTo(404));
    }

    @Test
    void anUnreachableProviderIsABadGateway() throws IOException {
        server.shutdown();

        assertThatThrownBy(() -> batches.retrieve("batch_up_1"))
                .isInstanceOfSatisfying(BatchProviderException.class, e -> assertThat(e.status()).isEqualTo(502));
    }

    private RecordedRequest take() throws InterruptedException {
        return server.takeRequest(5, TimeUnit.SECONDS);
    }

    private static MockResponse json(int status, String body) {
        return new MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body);
    }

    private static MockWebServer started() {
        try {
            MockWebServer server = new MockWebServer();
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
