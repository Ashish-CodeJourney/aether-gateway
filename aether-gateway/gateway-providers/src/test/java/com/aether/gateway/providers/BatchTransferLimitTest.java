package com.aether.gateway.providers;

import com.aether.gateway.core.domain.batch.BatchProviderException;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.BatchCapability;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import com.aether.gateway.providers.anthropic.AnthropicAdapter;
import com.aether.gateway.providers.bedrock.BedrockAdapter;
import com.aether.gateway.providers.bedrock.BedrockBatchSettings;
import com.aether.gateway.providers.bedrock.BedrockConverseAdapter;
import com.aether.gateway.providers.bedrock.BedrockSettings;
import com.aether.gateway.providers.gemini.GeminiAdapter;
import com.aether.gateway.providers.mock.MockProviderAdapter;
import com.aether.gateway.providers.openai.OpenAiCompatibleAdapter;
import com.aether.gateway.providers.vertex.VertexAdapter;
import com.aether.gateway.providers.vertex.VertexPublisher;
import com.aether.gateway.providers.vertex.VertexSettings;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A batch moves whole files to and from a provider, which takes far
 * longer than one answer does. The calls a batch makes are therefore
 * held to the limit of a batch transfer and not to the limit of a
 * response, for every provider type that has a batch API.
 */
class BatchTransferLimitTest {

    private static final String JOB = "projects/acme/locations/us-central1/batchPredictionJobs/123";

    /** A provider type's batch API, pointed at a provider and built from clients with these limits. */
    private record Batches(String type, BiFunction<String, UpstreamHttp, BatchCapability> at) {

        @Override
        public String toString() {
            return type;
        }
    }

    static Stream<Batches> everyTypeWithABatchApi() {
        return Stream.of(
                new Batches("openai", (url, http) -> new OpenAiCompatibleAdapter("p", url, "sk-test", http.rest(), http.web()).batches().orElseThrow()),
                new Batches("mock", (url, http) -> new MockProviderAdapter("p", url, http.rest(), http.web()).batches().orElseThrow()),
                new Batches("gemini", (url, http) -> new GeminiAdapter("p", url, "key", http.rest(), http.web()).batches().orElseThrow()),
                new Batches("anthropic", (url, http) -> new AnthropicAdapter("p", url, "key", 1024, http.rest(), http.web()).batches().orElseThrow()),
                new Batches("vertex", (url, http) -> new VertexAdapter(
                        new VertexSettings("p", url + "/", "acme", "us-central1", 1024, VertexPublisher.GOOGLE, "acme-batches", url + "/"),
                        () -> "token", http.rest(), http.web()).batches().orElseThrow()),
                new Batches("bedrock", (url, http) -> new BedrockAdapter(bedrock(url), Clock.systemUTC(), http.rest(), http.web()).batches().orElseThrow()),
                new Batches("bedrock-converse",
                        (url, http) -> new BedrockConverseAdapter(bedrock(url), Clock.systemUTC(), http.rest(), http.web()).batches().orElseThrow()));
    }

    private static BedrockSettings bedrock(String url) {
        return new BedrockSettings("p", url + "/runtime", "us-east-1",
                AwsCredentialsProvider.fixed(new AwsCredentials("AKIDEXAMPLE", "secret", null)), 1024,
                new BedrockBatchSettings("s3://batch-bucket/aether", "arn:aws:iam::123456789012:role/BatchRole", url + "/control", url + "/s3"));
    }

    private static UpstreamHttp clientsWith(Duration response, Duration batchTransfer) {
        return UpstreamHttp.of(UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.of(Map.of(
                UpstreamLimit.RESPONSE, response, UpstreamLimit.BATCH_TRANSFER, batchTransfer))));
    }

    /** What the batch's status call ended with, or a failure of the test when it has not ended in ten seconds. */
    private static BatchProviderException failureOfAskingForAStatus(BatchCapability batches) throws InterruptedException, TimeoutException {
        CompletableFuture<Object> asked = new CompletableFuture<>();
        Thread.ofVirtual().start(() -> {
            try {
                asked.complete(batches.retrieve(JOB));
            } catch (Throwable failure) {
                asked.completeExceptionally(failure);
            }
        });
        try {
            Object batch = asked.get(10, TimeUnit.SECONDS);
            throw new AssertionError("the provider's failure was expected, got " + batch);
        } catch (ExecutionException e) {
            assertThat(e.getCause()).isInstanceOf(BatchProviderException.class);
            return (BatchProviderException) e.getCause();
        }
    }

    @ParameterizedTest
    @MethodSource("everyTypeWithABatchApi")
    void aBatchCallMayTakeLongerThanTheLimitOfAResponse(Batches batches) throws Exception {
        try (StallingProvider slow = StallingProvider.thatFailsAfter(Duration.ofMillis(900))) {
            BatchCapability api = batches.at().apply(slow.baseUrl(), clientsWith(Duration.ofMillis(300), Duration.ofSeconds(30)));

            BatchProviderException failure = failureOfAskingForAStatus(api);

            assertThat(failure.status()).as("the provider's own answer, which came after the response limit").isEqualTo(500);
        }
    }

    @ParameterizedTest
    @MethodSource("everyTypeWithABatchApi")
    void aBatchCallIsCutAtTheLimitOfABatchTransfer(Batches batches) throws Exception {
        try (StallingProvider silent = StallingProvider.thatNeverAnswers()) {
            BatchCapability api = batches.at().apply(silent.baseUrl(), clientsWith(Duration.ofMinutes(5), Duration.ofMillis(400)));

            BatchProviderException failure = failureOfAskingForAStatus(api);

            assertThat(failure.status()).isEqualTo(502);
            assertThat(silent.connectionsAccepted()).isEqualTo(1);
        }
    }
}
