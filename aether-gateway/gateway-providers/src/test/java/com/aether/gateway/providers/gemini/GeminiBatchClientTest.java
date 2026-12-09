package com.aether.gateway.providers.gemini;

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

class GeminiBatchClientTest {

    private static final String RUNNING = """
            {"name": "batches/b1", "metadata": {"@type": "type.googleapis.com/google.ai.generativelanguage.v1main.GenerateContentBatch",
             "name": "batches/b1", "state": "%s", "batchStats": {"requestCount": "2", "successfulRequestCount": "%s",
             "failedRequestCount": "%s"}}}
            """;

    private static final String SUCCEEDED_INLINE = """
            {"name": "batches/b1", "done": true, "metadata": {"name": "batches/b1", "state": "BATCH_STATE_SUCCEEDED",
              "batchStats": {"requestCount": "2", "successfulRequestCount": "1", "failedRequestCount": "1"}},
             "response": {"@type": "type.googleapis.com/google.ai.generativelanguage.v1main.GenerateContentBatchOutput",
              "inlinedResponses": {"inlinedResponses": [
                {"response": {"candidates": [{"content": {"role": "model", "parts": [{"text": "hello"}]}, "finishReason": "STOP"}],
                  "usageMetadata": {"promptTokenCount": 7, "candidatesTokenCount": 3, "totalTokenCount": 10}},
                 "metadata": {"key": "a"}},
                {"error": {"code": 400, "message": "bad request"}, "metadata": {"key": "b"}}
              ]}}}
            """;

    private final MockWebServer server = started();
    private final BatchCapability batches = new GeminiAdapter(
            "gemini", server.url("/").toString(), "g-key", RestClient.builder(), WebClient.builder())
            .batches().orElseThrow();

    @AfterEach
    void stop() throws IOException {
        server.shutdown();
    }

    private static BatchRequest line(String customId, String text) {
        return new BatchRequest(customId,
                new ChatCompletionRequest("gemini-2.5-flash", List.of(new ChatMessage("user", text)), false));
    }

    @Test
    void takesItsInputWhenTheBatchIsCreated() {
        assertThat(batches.storesInput()).isFalse();
    }

    @Test
    void createsAnInlineBatchForTheRequestsModelKeyedByCustomId() throws InterruptedException {
        server.enqueue(json(200, RUNNING.formatted("BATCH_STATE_PENDING", "0", "0")));

        ProviderBatch batch = batches.create(BatchSubmission.ofRequests(List.of(line("a", "hi"), line("b", "yo"))),
                "/v1/chat/completions", "24h");

        RecordedRequest request = take();
        assertThat(request.getPath()).isEqualTo("/v1beta/models/gemini-2.5-flash:batchGenerateContent?key=g-key");
        String body = request.getBody().readUtf8();
        assertThat(body).contains("\"input_config\"").contains("\"requests\"")
                .contains("\"key\":\"a\"").contains("\"key\":\"b\"").contains("\"text\":\"hi\"").contains("\"text\":\"yo\"");
        assertThat(batch).isEqualTo(new ProviderBatch("batches/b1", "validating", null, new BatchCounts(2, 0, 0)));
    }

    @Test
    void mapsGeminiBatchStatesToOpenAiStatusNames() {
        server.enqueue(json(200, RUNNING.formatted("BATCH_STATE_RUNNING", "1", "0")));
        server.enqueue(json(200, RUNNING.formatted("BATCH_STATE_FAILED", "0", "2")));
        server.enqueue(json(200, RUNNING.formatted("BATCH_STATE_EXPIRED", "0", "0")));

        assertThat(batches.retrieve("batches/b1").status()).isEqualTo("in_progress");
        assertThat(batches.retrieve("batches/b1").status()).isEqualTo("failed");
        assertThat(batches.retrieve("batches/b1").status()).isEqualTo("expired");
    }

    @Test
    void aSucceededBatchReportsItsNameAsTheOutputFile() throws InterruptedException {
        server.enqueue(json(200, SUCCEEDED_INLINE));

        ProviderBatch batch = batches.retrieve("batches/b1");

        assertThat(take().getPath()).isEqualTo("/v1beta/batches/b1?key=g-key");
        assertThat(batch).isEqualTo(new ProviderBatch("batches/b1", "completed", "batches/b1", new BatchCounts(2, 1, 1)));
    }

    @Test
    void cancelsABatch() throws InterruptedException {
        server.enqueue(json(200, "{}"));
        server.enqueue(json(200, RUNNING.formatted("BATCH_STATE_CANCELLED", "0", "0")));

        ProviderBatch batch = batches.cancel("batches/b1");

        RecordedRequest cancel = take();
        assertThat(cancel.getMethod()).isEqualTo("POST");
        assertThat(cancel.getPath()).isEqualTo("/v1beta/batches/b1:cancel?key=g-key");
        assertThat(batch.status()).isEqualTo("cancelled");
    }

    @Test
    void inlinedResponsesBecomeOneOutcomePerLineWithSummedUsage() {
        server.enqueue(json(200, SUCCEEDED_INLINE));

        BatchResults results = batches.results("batches/b1");

        assertThat(results.inputTokens()).isEqualTo(7);
        assertThat(results.outputTokens()).isEqualTo(3);
        assertThat(results.outcomes()).extracting(BatchOutcome::customId).containsExactly("a", "b");
        assertThat(results.outcomes().getFirst().response().choices().getFirst().message().content()).isEqualTo("hello");
        assertThat(results.outcomes().get(1).succeeded()).isFalse();
        assertThat(results.outcomes().get(1).status()).isEqualTo(400);
        assertThat(results.outcomes().get(1).message()).isEqualTo("bad request");
    }

    @Test
    void aResponsesFileIsDownloadedAndReadLineByLine() throws InterruptedException {
        server.enqueue(json(200, """
                {"name": "batches/b1", "metadata": {"name": "batches/b1", "state": "BATCH_STATE_SUCCEEDED",
                  "output": {"responsesFile": "files/out-1"}}}
                """));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {"key": "a", "response": {"candidates": [{"content": {"role": "model", "parts": [{"text": "hi"}]}, "finishReason": "STOP"}], "usageMetadata": {"promptTokenCount": 4, "candidatesTokenCount": 2}}}
                {"key": "b", "error": {"code": 500, "message": "boom"}}
                """));

        BatchResults results = batches.results("batches/b1");

        take();
        assertThat(take().getPath()).isEqualTo("/download/v1beta/files/out-1:download?alt=media&key=g-key");
        assertThat(results.outcomes()).extracting(BatchOutcome::customId).containsExactly("a", "b");
        assertThat(results.inputTokens()).isEqualTo(4);
        assertThat(results.outputTokens()).isEqualTo(2);
    }

    @Test
    void aRefusedCallIsABatchProviderException() {
        server.enqueue(json(429, "{\"error\": {\"message\": \"quota\"}}"));

        assertThatThrownBy(() -> batches.retrieve("batches/b1"))
                .isInstanceOf(BatchProviderException.class)
                .extracting(e -> ((BatchProviderException) e).status()).isEqualTo(429);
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
