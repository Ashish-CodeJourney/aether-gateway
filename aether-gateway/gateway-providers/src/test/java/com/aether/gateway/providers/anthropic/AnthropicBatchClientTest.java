package com.aether.gateway.providers.anthropic;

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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AnthropicBatchClientTest {

    private static final String BATCH_JSON = """
            {"id": "msgbatch_1", "type": "message_batch", "processing_status": "%s",
             "request_counts": {"processing": %d, "succeeded": %d, "errored": %d, "canceled": %d, "expired": %d},
             "results_url": %s}
            """;

    private final MockWebServer server = started();
    private final BatchCapability batches = new AnthropicAdapter(
            "anthropic", server.url("/v1").toString(), "test-key", 1024, RestClient.builder(), WebClient.builder())
            .batches().orElseThrow();

    @AfterEach
    void stop() throws IOException {
        server.shutdown();
    }

    private static String batch(String status, int processing, int succeeded, int errored, int canceled, int expired) {
        String url = "ended".equals(status) ? "\"https://api.anthropic.com/v1/messages/batches/msgbatch_1/results\"" : "null";
        return BATCH_JSON.formatted(status, processing, succeeded, errored, canceled, expired, url);
    }

    @Test
    void theGatewayKeepsTheInputBecauseAnthropicHasNoBatchFileApi() {
        assertThat(batches.storesInput()).isFalse();
    }

    @Test
    void createsABatchWithEveryLineTranslatedToMessagesParams() throws InterruptedException {
        server.enqueue(json(200, batch("in_progress", 2, 0, 0, 0, 0)));
        var request = new ChatCompletionRequest("claude-haiku", List.of(new ChatMessage("system", "be brief"), new ChatMessage("user", "hi")), false);

        ProviderBatch created = batches.create(BatchSubmission.ofRequests(List.of(
                new BatchRequest("a", request), new BatchRequest("b", request))), "/v1/chat/completions", "24h");

        RecordedRequest sent = take();
        assertThat(sent.getPath()).isEqualTo("/v1/messages/batches");
        assertThat(sent.getHeader("x-api-key")).isEqualTo("test-key");
        assertThat(sent.getHeader("anthropic-version")).isEqualTo("2023-06-01");
        JsonNode body = JsonMapper.builder().build().readTree(sent.getBody().readUtf8());
        assertThat(body.path("requests")).hasSize(2);
        assertThat(body.path("requests").get(0).path("custom_id").asString()).isEqualTo("a");
        JsonNode params = body.path("requests").get(0).path("params");
        assertThat(params.path("model").asString()).isEqualTo("claude-haiku");
        assertThat(params.path("max_tokens").asInt()).isEqualTo(1024);
        assertThat(params.path("system").toString()).contains("be brief");
        assertThat(params.has("stream")).isFalse();
        assertThat(created).isEqualTo(new ProviderBatch("msgbatch_1", "in_progress", null, new BatchCounts(2, 0, 0)));
    }

    @Test
    void anEndedBatchIsCompletedWithItsIdAsTheOutputFile() throws InterruptedException {
        server.enqueue(json(200, batch("ended", 0, 2, 1, 0, 1)));

        ProviderBatch batch = batches.retrieve("msgbatch_1");

        assertThat(take().getPath()).isEqualTo("/v1/messages/batches/msgbatch_1");
        assertThat(batch).isEqualTo(new ProviderBatch("msgbatch_1", "completed", "msgbatch_1", new BatchCounts(4, 2, 2)));
    }

    @Test
    void anEndedBatchWhoseRequestsWereAllCanceledIsCancelled() {
        server.enqueue(json(200, batch("ended", 0, 0, 0, 3, 0)));

        assertThat(batches.retrieve("msgbatch_1").status()).isEqualTo("cancelled");
    }

    @Test
    void cancellingAsksAnthropicAndReportsCancelling() throws InterruptedException {
        server.enqueue(json(200, batch("canceling", 2, 0, 0, 0, 0)));

        ProviderBatch batch = batches.cancel("msgbatch_1");

        RecordedRequest sent = take();
        assertThat(sent.getMethod()).isEqualTo("POST");
        assertThat(sent.getPath()).isEqualTo("/v1/messages/batches/msgbatch_1/cancel");
        assertThat(batch.status()).isEqualTo("cancelling");
    }

    @Test
    void resultsAreTranslatedToOneOutcomePerLineWithSummedUsage() throws InterruptedException {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {"custom_id":"a","result":{"type":"succeeded","message":{"id":"msg_1","type":"message","role":"assistant","model":"claude-haiku","content":[{"type":"text","text":"hello"}],"stop_reason":"end_turn","usage":{"input_tokens":10,"output_tokens":5}}}}
                {"custom_id":"b","result":{"type":"errored","error":{"type":"error","error":{"type":"invalid_request_error","message":"bad prompt"}}}}
                {"custom_id":"c","result":{"type":"expired"}}
                """));

        BatchResults results = batches.results("msgbatch_1");

        assertThat(take().getPath()).isEqualTo("/v1/messages/batches/msgbatch_1/results");
        assertThat(results.inputTokens()).isEqualTo(10);
        assertThat(results.outputTokens()).isEqualTo(5);
        assertThat(results.outcomes()).extracting(BatchOutcome::customId).containsExactly("a", "b", "c");
        BatchOutcome ok = results.outcomes().getFirst();
        assertThat(ok.succeeded()).isTrue();
        assertThat(ok.response().choices().getFirst().message().content()).isEqualTo("hello");
        assertThat(results.outcomes().get(1)).satisfies(failed -> {
            assertThat(failed.succeeded()).isFalse();
            assertThat(failed.code()).isEqualTo("invalid_request_error");
            assertThat(failed.message()).isEqualTo("bad prompt");
        });
        assertThat(results.outcomes().get(2).code()).isEqualTo("expired");
    }

    @Test
    void aProviderRefusalCarriesItsStatus() {
        server.enqueue(json(404, """
                {"type": "error", "error": {"type": "not_found_error", "message": "No such batch"}}
                """));

        assertThatThrownBy(() -> batches.retrieve("nope"))
                .isInstanceOfSatisfying(BatchProviderException.class, e -> assertThat(e.status()).isEqualTo(404));
    }

    @Test
    void anUnreachableProviderIsABadGateway() throws IOException {
        server.shutdown();

        assertThatThrownBy(() -> batches.retrieve("msgbatch_1"))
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
            var server = new MockWebServer();
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
