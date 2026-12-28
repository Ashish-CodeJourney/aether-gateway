package com.aether.gateway.starter;

import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.domain.StreamAttribution;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.cost.CostEstimate;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import reactor.adapter.JdkFlowAdapter;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Whatever type of provider answered, the answer itself says which
 * provider it was, the model it was called with and the tokens it used,
 * and can be priced from that, streamed or not. A built-in type added
 * without a row here fails the first test.
 */
class AnswerCostForEveryProviderTypeTest {

    private static final Usage USED = Usage.of(WireStandIns.PROMPT_TOKENS, WireStandIns.COMPLETION_TOKENS);

    @TempDir
    Path dir;

    @Test
    void everyBuiltInProviderTypeIsCovered() {
        assertThat(EveryProviderType.names().stream().filter(BuiltInProviderTypes::contains))
                .containsExactlyElementsOf(BuiltInProviderTypes.sorted());
    }

    @TestFactory
    Stream<DynamicTest> aCompletionSaysWhoServedItWithWhichModelAndWhatItUsed() {
        return EveryProviderType.names().stream().map(provider -> DynamicTest.dynamicTest(provider, () ->
                EveryProviderType.withStarter(dir, new WireStandIns(), (chat, stream, costs) -> {
            ProviderResponse response = chat.complete(request(provider, false));

            assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
                assertThat(completion.servedByProvider()).isEqualTo(provider);
                assertThat(completion.servedModel()).isEqualTo(EveryProviderType.MODEL);
                assertThat(completion.cacheHit()).isFalse();
                assertUsage(provider, completion.response().usage());
                assertPriced(costs.estimate(completion), completion.response().usage());
            });
        })));
    }

    @TestFactory
    Stream<DynamicTest> aStreamSaysWhoServedItWithWhichModelAndWhatItUsedOnceItHasEnded() {
        return EveryProviderType.names().stream().map(provider -> DynamicTest.dynamicTest(provider, () ->
                EveryProviderType.withStarter(dir, new WireStandIns(), (chat, streams, costs) -> {
            Flow.Publisher<StreamChunk> stream = streams.stream(request(provider, true));
            JdkFlowAdapter.flowPublisherToFlux(stream).blockLast(Duration.ofSeconds(20));

            StreamAttribution served = AttributedStream.attributionOf(stream).orElseThrow();
            assertThat(served.servedByProvider()).isEqualTo(provider);
            assertThat(served.servedModel()).isEqualTo(EveryProviderType.MODEL);
            assertThat(served.cacheHit()).isFalse();
            assertThat(served.usage()).as("usage of a stream from " + provider).isPresent();
            assertUsage(provider, served.usage().orElseThrow());
            assertPriced(costs.estimate(stream), served.usage().orElseThrow());
        })));
    }

    /** The echo provider answers in-process and estimates its own tokens. */
    private static void assertUsage(String provider, Usage usage) {
        if ("echo".equals(provider)) {
            assertThat(usage.totalTokens()).isPositive();
        } else {
            assertThat(usage).isEqualTo(USED);
        }
    }

    /** One dollar per million tokens in, two per million out: see {@link EveryProviderType}. */
    private static void assertPriced(CostEstimate cost, Usage usage) {
        assertThat(cost.amountUsd()).hasValueSatisfying(usd -> assertThat(usd.doubleValue())
                .isCloseTo((usage.promptTokens() + 2.0 * usage.completionTokens()) / 1_000_000, org.assertj.core.data.Offset.offset(1e-12)));
    }

    private static ChatCompletionRequest request(String provider, boolean stream) {
        return new ChatCompletionRequest(EveryProviderType.routeTo(provider), List.of(new ChatMessage("user", "hello")), stream);
    }
}
