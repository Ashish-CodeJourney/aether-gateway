package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.AttributedStream;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

/** In the log a stream is a call once it is subscribed to, and as many calls as it has subscriptions, as in the router. */
class SubscribedStreamsInTheLogTest {

    private static final ChatCompletionRequest HELLO = ChatCompletionRequest.builder("chat").user("hello").streamed().build();

    @Test
    void eachSubscriptionIsACallWithItsOwnAttempts() {
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.connectionReset());
        MockLlm fallback = MockLlm.named("fallback").alwaysReplies(Reply.text("hi").usage(3, 2));
        AetherTestGateway gateway = AetherTestGateway.builder().providers(primary, fallback).maxRetriesPerProvider(0).build();
        Flow.Publisher<StreamChunk> stream = gateway.stream(HELLO);

        assertThat(StreamResult.of(stream).text()).isEqualTo("hi");
        GatewayCall first = gateway.lastCall();
        assertThat(StreamResult.of(stream).text()).isEqualTo("hi");

        assertThat(gateway.calls()).hasSize(2).allSatisfy(call -> {
            assertThat(call.attempts()).extracting(Attempt::number, Attempt::provider)
                    .containsExactly(tuple(1, "primary"), tuple(2, "fallback"));
            assertThat(call.upstreamAttempts()).isEqualTo(2);
            assertThat(call.servedBy()).contains("fallback");
        });
        assertThat(gateway.calls().getFirst()).isEqualTo(first);
        assertThat(((AttributedStream) stream).attribution()).hasValueSatisfying(
                latest -> assertThat(latest.servedByProvider()).isEqualTo("fallback"));
    }

    @Test
    void aStreamNobodySubscribesToReservesNothingAndIsNoCall() {
        TestQuota quota = TestQuota.enforcingBudgets();
        AetherTestGateway gateway = AetherTestGateway.builder().providers(MockLlm.named("primary").alwaysReplies(Reply.text("hi").usage(3, 2)))
                .quota(quota).apiKey(new ApiKeyContext("key", null, null, 1_000L)).build();

        Flow.Publisher<StreamChunk> stream = gateway.stream(HELLO);

        assertThat(gateway.calls()).isEmpty();
        assertThat(quota.usedTokens("key")).isZero();
        assertThat(((AttributedStream) stream).attribution()).isEmpty();

        StreamResult.of(stream);
        StreamResult.of(stream);

        assertThat(quota.usedTokens("key")).as("each subscription is charged what it used").isEqualTo(10);
    }
}
