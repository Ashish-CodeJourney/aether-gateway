package com.aether.gateway.providers.bedrock;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.batch.BatchOutcome;
import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.batch.BatchRequest;
import com.aether.gateway.core.domain.batch.BatchResults;
import com.aether.gateway.core.domain.batch.BatchSubmission;
import com.aether.gateway.core.domain.batch.ProviderBatch;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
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
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BedrockBatchTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String JOB_ARN = "arn:aws:bedrock:us-east-1:123456789012:model-invocation-job/abc123def456";
    private static final String MODEL = "anthropic.claude-3-haiku-20240307-v1:0";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-01T10:00:00Z"), ZoneOffset.UTC);

    private final MockWebServer server = started();

    @AfterEach
    void stop() throws IOException {
        server.shutdown();
    }

    private BedrockSettings settings(BedrockBatchSettings batch) {
        return new BedrockSettings("bedrock-test", server.url("/runtime").toString(), "us-east-1",
                AwsCredentialsProvider.fixed(new AwsCredentials("AKIDEXAMPLE", "secret", null)), 1024, batch);
    }

    private BedrockBatchSettings batchSettings() {
        return new BedrockBatchSettings("s3://batch-bucket/aether", "arn:aws:iam::123456789012:role/BatchRole",
                server.url("/control").toString(), server.url("/s3").toString());
    }

    private BatchCapability invokeBatches() {
        return new BedrockAdapter(settings(batchSettings()), CLOCK, RestClient.builder(), WebClient.builder()).batches().orElseThrow();
    }

    private BatchCapability converseBatches() {
        return new BedrockConverseAdapter(settings(batchSettings()), CLOCK, RestClient.builder(), WebClient.builder()).batches().orElseThrow();
    }

    private static BatchSubmission twoLines() {
        return BatchSubmission.ofRequests(List.of(
                new BatchRequest("a", new ChatCompletionRequest(MODEL, List.of(new ChatMessage("user", "hi")), false)),
                new BatchRequest("b", new ChatCompletionRequest(MODEL, List.of(new ChatMessage("user", "yo")), false))));
    }

    @Test
    void noBatchesWithoutAStorageLocationAndRole() {
        ProviderAdapter adapter = new BedrockAdapter(settings(null), CLOCK, RestClient.builder(), WebClient.builder());
        ProviderAdapter converse = new BedrockConverseAdapter(settings(null), CLOCK, RestClient.builder(), WebClient.builder());
        ProviderAdapter blankRole = new BedrockAdapter(settings(new BedrockBatchSettings("s3://b/p", " ", null, null)),
                CLOCK, RestClient.builder(), WebClient.builder());

        assertThat(adapter.batches()).isEmpty();
        assertThat(converse.batches()).isEmpty();
        assertThat(blankRole.batches()).isEmpty();
    }

    @Test
    void theGatewayKeepsTheInput() {
        assertThat(invokeBatches().storesInput()).isFalse();
    }

    @Test
    void creatingWritesInvokeModelRecordsToS3AndStartsAJob() throws InterruptedException {
        server.enqueue(new MockResponse().setResponseCode(200));
        server.enqueue(json("{\"jobArn\":\"" + JOB_ARN + "\"}"));

        ProviderBatch batch = invokeBatches().create(twoLines(), "/v1/chat/completions", "24h");

        RecordedRequest put = take();
        assertThat(put.getMethod()).isEqualTo("PUT");
        assertThat(put.getPath()).startsWith("/s3/batch-bucket/aether/").endsWith("/input.jsonl");
        assertThat(put.getHeader("Authorization")).contains("/us-east-1/s3/aws4_request");
        assertThat(put.getHeader("x-amz-content-sha256")).hasSize(64);
        List<JsonNode> records = put.getBody().readUtf8().lines().map(JSON::readTree).toList();
        assertThat(records).extracting(record -> record.path("recordId").asString()).containsExactly("a", "b");
        assertThat(records.getFirst().path("modelInput").path("anthropic_version").asString()).isEqualTo("bedrock-2023-05-31");
        assertThat(records.getFirst().path("modelInput").path("messages").get(0).path("role").asString()).isEqualTo("user");
        String folder = put.getPath().substring("/s3/batch-bucket/".length(), put.getPath().length() - "input.jsonl".length());

        RecordedRequest create = take();
        assertThat(create.getMethod()).isEqualTo("POST");
        assertThat(create.getPath()).isEqualTo("/control/model-invocation-job");
        assertThat(create.getHeader("Authorization")).contains("/us-east-1/bedrock/aws4_request");
        JsonNode body = JSON.readTree(create.getBody().readUtf8());
        assertThat(body.path("modelId").asString()).isEqualTo(MODEL);
        assertThat(body.path("roleArn").asString()).isEqualTo("arn:aws:iam::123456789012:role/BatchRole");
        assertThat(body.path("jobName").asString()).matches("[a-zA-Z0-9-]{1,63}");
        assertThat(body.path("inputDataConfig").path("s3InputDataConfig").path("s3Uri").asString())
                .isEqualTo("s3://batch-bucket/" + folder + "input.jsonl");
        assertThat(body.path("outputDataConfig").path("s3OutputDataConfig").path("s3Uri").asString())
                .isEqualTo("s3://batch-bucket/" + folder + "output/");
        assertThat(body.has("modelInvocationType")).isFalse();

        assertThat(batch.id()).isEqualTo(JOB_ARN);
        assertThat(batch.status()).isEqualTo("validating");
        assertThat(batch.counts().total()).isEqualTo(2);
    }

    @Test
    void theConverseAdapterSendsConverseRecords() throws InterruptedException {
        server.enqueue(new MockResponse().setResponseCode(200));
        server.enqueue(json("{\"jobArn\":\"" + JOB_ARN + "\"}"));

        converseBatches().create(twoLines(), "/v1/chat/completions", "24h");

        JsonNode record = JSON.readTree(take().getBody().readUtf8().lines().findFirst().orElseThrow());
        assertThat(record.path("modelInput").path("messages").get(0).path("content").get(0).path("text").asString()).isEqualTo("hi");
        assertThat(JSON.readTree(take().getBody().readUtf8()).path("modelInvocationType").asString()).isEqualTo("Converse");
    }

    @Test
    void retrievingReadsTheJobsRecordCountsAndPointsAtTheOutput() throws InterruptedException {
        server.enqueue(json(job("InProgress", 2, 1, 0)));
        server.enqueue(json(job("Completed", 2, 1, 1)));

        BatchCapability batches = invokeBatches();
        ProviderBatch running = batches.retrieve(JOB_ARN);
        ProviderBatch done = batches.retrieve(JOB_ARN);

        RecordedRequest get = take();
        assertThat(get.getMethod()).isEqualTo("GET");
        assertThat(get.getPath()).isEqualTo("/control/model-invocation-job/" + JOB_ARN.replace(":", "%3A").replace("/", "%2F"));
        assertThat(running.status()).isEqualTo("in_progress");
        assertThat(running.outputFileId()).isNull();
        assertThat(running.counts()).isEqualTo(new com.aether.gateway.core.domain.batch.BatchCounts(2, 1, 0));
        assertThat(done.status()).isEqualTo("completed");
        assertThat(done.outputFileId()).isEqualTo("s3://batch-bucket/aether/f1/output/abc123def456/input.jsonl.out");
        assertThat(done.counts()).isEqualTo(new com.aether.gateway.core.domain.batch.BatchCounts(2, 1, 1));
        take();
        assertThat(server.getRequestCount()).as("counts come from GetModelInvocationJob, not the manifest").isEqualTo(2);
    }

    @Test
    void aStoppedOrPartiallyCompletedJobStillHasTheOutputOfTheRecordsItProcessed() {
        server.enqueue(json(job("Stopped", 2, 1, 0)));
        server.enqueue(json(job("PartiallyCompleted", 2, 1, 0)));

        BatchCapability batches = invokeBatches();
        ProviderBatch stopped = batches.retrieve(JOB_ARN);
        ProviderBatch partial = batches.retrieve(JOB_ARN);

        assertThat(stopped.status()).isEqualTo("cancelled");
        assertThat(stopped.outputFileId()).isEqualTo("s3://batch-bucket/aether/f1/output/abc123def456/input.jsonl.out");
        assertThat(partial.status()).isEqualTo("completed");
        assertThat(partial.outputFileId()).isNotNull();
    }

    @Test
    void aJobStoppedBeforeItWroteAnyOutputHasNoResults() {
        server.enqueue(new MockResponse().setResponseCode(404).setBody("<Error><Code>NoSuchKey</Code></Error>"));

        var results = invokeBatches().results("s3://batch-bucket/aether/f1/output/abc123def456/input.jsonl.out");

        assertThat(results.outcomes()).isEmpty();
        assertThat(results.inputTokens()).isZero();
    }

    @Test
    void everyBedrockStatusHasAnOpenAiName() {
        assertThat(BedrockBatchClient.openAiStatus("Submitted")).isEqualTo("validating");
        assertThat(BedrockBatchClient.openAiStatus("Validating")).isEqualTo("validating");
        assertThat(BedrockBatchClient.openAiStatus("Scheduled")).isEqualTo("validating");
        assertThat(BedrockBatchClient.openAiStatus("InProgress")).isEqualTo("in_progress");
        assertThat(BedrockBatchClient.openAiStatus("Stopping")).isEqualTo("cancelling");
        assertThat(BedrockBatchClient.openAiStatus("Stopped")).isEqualTo("cancelled");
        assertThat(BedrockBatchClient.openAiStatus("Completed")).isEqualTo("completed");
        assertThat(BedrockBatchClient.openAiStatus("PartiallyCompleted")).isEqualTo("completed");
        assertThat(BedrockBatchClient.openAiStatus("Failed")).isEqualTo("failed");
        assertThat(BedrockBatchClient.openAiStatus("Expired")).isEqualTo("expired");
    }

    @Test
    void cancellingStopsTheJob() throws InterruptedException {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
        server.enqueue(json(job("Stopping")));

        ProviderBatch batch = invokeBatches().cancel(JOB_ARN);

        RecordedRequest stop = take();
        assertThat(stop.getMethod()).isEqualTo("POST");
        assertThat(stop.getPath()).endsWith("/stop").startsWith("/control/model-invocation-job/arn%3Aaws");
        assertThat(batch.status()).isEqualTo("cancelling");
    }

    @Test
    void resultsTranslateEachRecordToAnOutcome() throws InterruptedException {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {"recordId":"a","modelInput":{},"modelOutput":{"id":"msg_1","type":"message","role":"assistant","model":"claude","content":[{"type":"text","text":"hello"}],"stop_reason":"end_turn","usage":{"input_tokens":10,"output_tokens":4}}}
                {"recordId":"b","modelInput":{},"error":{"errorCode":400,"errorMessage":"Malformed input"}}
                """));

        BatchResults results = invokeBatches().results("s3://batch-bucket/aether/f1/output/abc123def456/input.jsonl.out");

        assertThat(take().getPath()).isEqualTo("/s3/batch-bucket/aether/f1/output/abc123def456/input.jsonl.out");
        assertThat(results.translated()).isTrue();
        assertThat(results.inputTokens()).isEqualTo(10);
        assertThat(results.outputTokens()).isEqualTo(4);
        BatchOutcome ok = results.outcomes().get(0);
        assertThat(ok.customId()).isEqualTo("a");
        assertThat(ok.response().choices().getFirst().message().content()).isEqualTo("hello");
        BatchOutcome failed = results.outcomes().get(1);
        assertThat(failed.customId()).isEqualTo("b");
        assertThat(failed.succeeded()).isFalse();
        assertThat(failed.status()).isEqualTo(400);
        assertThat(failed.message()).isEqualTo("Malformed input");
    }

    @Test
    void converseResultsAreReadAsConverseResponses() {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("""
                {"recordId":"a","modelInput":{},"modelOutput":{"output":{"message":{"role":"assistant","content":[{"text":"hey"}]}},"stopReason":"end_turn","usage":{"inputTokens":7,"outputTokens":2}}}
                """));

        BatchResults results = converseBatches().results("s3://batch-bucket/aether/f1/output/abc123def456/input.jsonl.out");

        assertThat(results.outcomes().getFirst().response().choices().getFirst().message().content()).isEqualTo("hey");
        assertThat(results.inputTokens()).isEqualTo(7);
    }

    @Test
    void aRefusedCallBecomesABatchProviderException() {
        server.enqueue(new MockResponse().setResponseCode(403).setBody("{\"message\":\"denied\"}"));

        assertThatThrownBy(() -> invokeBatches().retrieve(JOB_ARN))
                .isInstanceOf(BatchProviderException.class)
                .satisfies(e -> assertThat(((BatchProviderException) e).status()).isEqualTo(403));
    }

    private static String job(String status) {
        return job(status, 0, 0, 0);
    }

    private static String job(String status, int total, int succeeded, int errored) {
        return """
                {"jobArn":"%s","status":"%s","modelId":"%s","totalRecordCount":%d,"processedRecordCount":%d,
                 "successRecordCount":%d,"errorRecordCount":%d,
                 "inputDataConfig":{"s3InputDataConfig":{"s3Uri":"s3://batch-bucket/aether/f1/input.jsonl"}},
                 "outputDataConfig":{"s3OutputDataConfig":{"s3Uri":"s3://batch-bucket/aether/f1/output/"}}}
                """.formatted(JOB_ARN, status, MODEL, total, succeeded + errored, succeeded, errored);
    }

    private RecordedRequest take() throws InterruptedException {
        return server.takeRequest(5, TimeUnit.SECONDS);
    }

    private static MockResponse json(String body) {
        return new MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body);
    }

    private static MockWebServer started() {
        try {
            var server = new MockWebServer();
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    static String utf8(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
