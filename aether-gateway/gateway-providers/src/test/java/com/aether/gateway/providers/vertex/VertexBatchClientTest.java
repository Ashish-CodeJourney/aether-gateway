package com.aether.gateway.providers.vertex;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.batch.BatchCounts;
import com.aether.gateway.core.domain.batch.BatchOutcome;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchRequest;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.BatchSubmission;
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
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VertexBatchClientTest {

    private static final String JOB = "projects/acme/locations/us-central1/batchPredictionJobs/123";

    private final MockWebServer server = started();

    @AfterEach
    void stop() throws IOException {
        server.shutdown();
    }

    private VertexSettings settings(VertexPublisher publisher, String bucket) {
        String base = server.url("/").toString();
        return new VertexSettings("vertex", base, "acme", "us-central1", 1024, publisher, bucket, base);
    }

    private BatchCapability batches(VertexPublisher publisher) {
        return new VertexAdapter(settings(publisher, "acme-batches"), () -> "tok", RestClient.builder(), WebClient.builder())
                .batches().orElseThrow();
    }

    private static BatchRequest line(String customId, String model, String text) {
        return new BatchRequest(customId, new ChatCompletionRequest(model, List.of(new ChatMessage("user", text)), false));
    }

    @Test
    void offersNoBatchesWithoutABucket() {
        var adapter = new VertexAdapter(settings(VertexPublisher.GOOGLE, null), () -> "tok", RestClient.builder(), WebClient.builder());

        assertThat(adapter.batches()).isEmpty();
    }

    @Test
    void uploadsTheTranslatedInputToTheBucketAndCreatesABatchPredictionJob() throws InterruptedException {
        var batches = batches(VertexPublisher.GOOGLE);
        server.enqueue(json(200, "{\"name\": \"aether-batches/x/input.jsonl\"}"));
        server.enqueue(json(200, "{\"name\": \"" + JOB + "\", \"state\": \"JOB_STATE_PENDING\"}"));

        ProviderBatch batch = batches.create(BatchSubmission.ofRequests(List.of(
                line("a", "gemini-2.5-flash", "hi"), line("b", "gemini-2.5-flash", "yo"))), "/v1/chat/completions", "24h");

        assertThat(batches.storesInput()).isFalse();
        RecordedRequest upload = take();
        assertThat(upload.getMethod()).isEqualTo("POST");
        assertThat(upload.getPath()).startsWith("/upload/storage/v1/b/acme-batches/o?uploadType=media&name=aether-batches/")
                .endsWith("/input.jsonl");
        assertThat(upload.getHeader("Authorization")).isEqualTo("Bearer tok");
        String input = upload.getBody().readUtf8();
        assertThat(input.lines()).hasSize(2);
        assertThat(input).contains("\"key\":\"a\"").contains("\"request\":{").contains("\"text\":\"hi\"");

        RecordedRequest create = take();
        assertThat(create.getPath()).isEqualTo("/v1/projects/acme/locations/us-central1/batchPredictionJobs");
        String body = create.getBody().readUtf8();
        assertThat(body).contains("\"model\":\"publishers/google/models/gemini-2.5-flash\"")
                .contains("\"instancesFormat\":\"jsonl\"").contains("gs://acme-batches/aether-batches/")
                .contains("\"predictionsFormat\":\"jsonl\"").contains("\"outputUriPrefix\":\"gs://acme-batches/aether-batches/");
        assertThat(batch).isEqualTo(new ProviderBatch(JOB, "validating", null, new BatchCounts(2, 0, 0)));
    }

    @Test
    void claudeOnVertexLinesCarryTheirCustomIdAndAnthropicBody() throws InterruptedException {
        var batches = batches(VertexPublisher.ANTHROPIC);
        server.enqueue(json(200, "{}"));
        server.enqueue(json(200, "{\"name\": \"" + JOB + "\", \"state\": \"JOB_STATE_QUEUED\"}"));

        batches.create(BatchSubmission.ofRequests(List.of(line("a", "claude-haiku-4-5", "hi"))), "/v1/chat/completions", "24h");

        assertThat(take().getBody().readUtf8()).contains("\"custom_id\":\"a\"").contains("\"anthropic_version\":\"vertex-2023-10-16\"")
                .contains("\"max_tokens\":1024");
        assertThat(take().getBody().readUtf8()).contains("\"model\":\"publishers/anthropic/models/claude-haiku-4-5\"");
    }

    @Test
    void retrievesAJobAndReportsItsOutputDirectoryOnceSucceeded() throws InterruptedException {
        var batches = batches(VertexPublisher.GOOGLE);
        server.enqueue(json(200, "{\"name\": \"" + JOB + "\", \"state\": \"JOB_STATE_RUNNING\"}"));
        server.enqueue(json(200, """
                {"name": "%s", "state": "JOB_STATE_SUCCEEDED",
                 "completionStats": {"successfulCount": "1", "failedCount": "1", "incompleteCount": "0"},
                 "outputInfo": {"gcsOutputDirectory": "gs://acme-batches/aether-batches/x/output/prediction-model-1"}}
                """.formatted(JOB)));

        assertThat(batches.retrieve(JOB).status()).isEqualTo("in_progress");
        assertThat(take().getPath()).isEqualTo("/v1/" + JOB);
        assertThat(batches.retrieve(JOB)).isEqualTo(new ProviderBatch(JOB, "completed",
                "gs://acme-batches/aether-batches/x/output/prediction-model-1", new BatchCounts(2, 1, 1)));
    }

    @Test
    void cancelsAJob() throws InterruptedException {
        var batches = batches(VertexPublisher.GOOGLE);
        server.enqueue(json(200, "{}"));
        server.enqueue(json(200, "{\"name\": \"" + JOB + "\", \"state\": \"JOB_STATE_CANCELLING\"}"));

        assertThat(batches.cancel(JOB).status()).isEqualTo("cancelling");
        RecordedRequest cancel = take();
        assertThat(cancel.getMethod()).isEqualTo("POST");
        assertThat(cancel.getPath()).isEqualTo("/v1/" + JOB + ":cancel");
    }

    @Test
    void resultsAreReadFromThePredictionFilesInTheOutputDirectory() throws InterruptedException {
        var batches = batches(VertexPublisher.GOOGLE);
        server.enqueue(json(200, """
                {"items": [{"name": "aether-batches/x/output/prediction-model-1/predictions.jsonl"},
                           {"name": "aether-batches/x/output/prediction-model-1/incremental_predictions.txt"}]}
                """));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {"key": "a", "request": {}, "status": "", "response": {"candidates": [{"content": {"role": "model", "parts": [{"text": "hello"}]}, "finishReason": "STOP"}], "usageMetadata": {"promptTokenCount": 5, "candidatesTokenCount": 2}}}
                {"key": "b", "request": {}, "status": "Bad Request: invalid", "response": {}}
                """));

        BatchResults results = batches.results("gs://acme-batches/aether-batches/x/output/prediction-model-1");

        RecordedRequest list = take();
        assertThat(list.getPath()).isEqualTo("/storage/v1/b/acme-batches/o?prefix=aether-batches/x/output/prediction-model-1/");
        assertThat(take().getPath())
                .isEqualTo("/storage/v1/b/acme-batches/o/aether-batches%2Fx%2Foutput%2Fprediction-model-1%2Fpredictions.jsonl?alt=media");
        assertThat(results.outcomes()).extracting(BatchOutcome::customId).containsExactly("a", "b");
        assertThat(results.outcomes().getFirst().response().choices().getFirst().message().content()).isEqualTo("hello");
        assertThat(results.outcomes().get(1).succeeded()).isFalse();
        assertThat(results.outcomes().get(1).message()).isEqualTo("Bad Request: invalid");
        assertThat(results.inputTokens()).isEqualTo(5);
        assertThat(results.outputTokens()).isEqualTo(2);
    }

    @Test
    void aClaudeRowWhoseStatusCarriesAnErrorFailsWithThatError() {
        var batches = batches(VertexPublisher.ANTHROPIC);
        server.enqueue(json(200, """
                {"items": [{"name": "aether-batches/x/output/prediction-model-1/predictions.jsonl"}]}
                """));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {"custom_id": "a", "request": {}, "status": "", "response": {"id": "msg_1", "type": "message", "role": "assistant", "model": "claude-haiku-4-5", "content": [{"type": "text", "text": "hi"}], "stop_reason": "end_turn", "usage": {"input_tokens": 3, "output_tokens": 1}}}
                {"custom_id": "b", "request": {}, "status": "Bad Request: prompt is too long", "response": {}}
                """));

        BatchResults results = batches.results("gs://acme-batches/aether-batches/x/output/prediction-model-1");

        assertThat(results.outcomes()).extracting(BatchOutcome::customId).containsExactly("a", "b");
        assertThat(results.outcomes().getFirst().succeeded()).isTrue();
        assertThat(results.outcomes().get(1).succeeded()).isFalse();
        assertThat(results.outcomes().get(1).message()).isEqualTo("Bad Request: prompt is too long");
    }

    @Test
    void aRefusedCallIsABatchProviderException() {
        var batches = batches(VertexPublisher.GOOGLE);
        server.enqueue(json(403, "{}"));

        assertThatThrownBy(() -> batches.retrieve(JOB))
                .isInstanceOf(BatchProviderException.class)
                .extracting(e -> ((BatchProviderException) e).status()).isEqualTo(403);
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
