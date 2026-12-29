package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.RouteConfig;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The model a price list is keyed by is the one the provider was called with, not the alias asked for or the name it reports. */
class ServedModelTest {

    private static final RouteConfig SUPPORT = new RouteConfig("support", List.of(
            new ChainMember("primary", "gpt-5-mini", null), new ChainMember("fallback", "claude-haiku-5-5", null)));

    private static AetherTestGateway gatewayOn(MockLlm primary, MockLlm fallback) {
        return AetherTestGateway.builder().providers(primary, fallback).route(SUPPORT).build();
    }

    @Test
    void aCallAndItsResultNameTheModelTheServingProviderWasCalledWith() {
        AetherTestGateway gateway = gatewayOn(MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable()),
                MockLlm.named("fallback").alwaysReplies("hello"));

        ChatResult result = gateway.chat("support", "Hi");

        assertThat(result.servedModel()).contains("claude-haiku-5-5");
        assertThat(gateway.lastCall().servedModel()).contains("claude-haiku-5-5");
        assertThat(gateway.lastCall().model()).isEqualTo("support");
    }

    @Test
    void aStreamNamesItToo() {
        AetherTestGateway gateway = gatewayOn(MockLlm.named("primary").alwaysReplies("hello there"), MockLlm.named("fallback"));

        StreamResult result = gateway.stream("support", "Hi");

        assertThat(result.servedModel()).contains("gpt-5-mini");
        assertThat(gateway.lastCall().servedModel()).contains("gpt-5-mini");
    }

    @Test
    void aStreamThatBrokeNamesTheModelItWasOn() {
        AetherTestGateway gateway = gatewayOn(
                MockLlm.named("primary").alwaysReplies("one two three").streamsAs(Streaming.byWord().dropAfter(1)), MockLlm.named("fallback"));

        gateway.stream("support", "Hi");

        assertThat(gateway.lastCall().servedBy()).contains("primary");
        assertThat(gateway.lastCall().servedModel()).contains("gpt-5-mini");
    }

    @Test
    void anEmbeddingCallNamesItToo() {
        AetherTestGateway gateway = gatewayOn(MockLlm.named("primary").embeds(3), MockLlm.named("fallback"));

        gateway.embed("support", "text");

        assertThat(gateway.lastCall().servedModel()).contains("gpt-5-mini");
    }

    @Test
    void aCallNobodyServedHasNone() {
        AetherTestGateway gateway = gatewayOn(MockLlm.named("primary").alwaysFails(Failure.status(400)), MockLlm.named("fallback"));

        assertThat(gateway.chat("support", "Hi").servedModel()).isEmpty();
        assertThat(gateway.lastCall().servedModel()).isEmpty();
    }

    @Test
    void aMockCanReportADatedModelNameAsRealProvidersDo() {
        AetherTestGateway gateway = gatewayOn(
                MockLlm.named("primary").alwaysReplies("hello").reportsModel("gpt-5-mini-2025-08-07"), MockLlm.named("fallback"));

        ChatResult result = gateway.chat("support", "Hi");

        assertThat(result.completion().model()).isEqualTo("gpt-5-mini-2025-08-07");
        assertThat(result.servedModel()).contains("gpt-5-mini");
    }

    @Test
    void aReplysOwnModelNameWinsAndResetForgetsTheMocks() {
        MockLlm mock = MockLlm.named("primary").reportsModel("from-the-mock").alwaysReplies(Reply.text("hello").model("from-the-reply"));

        assertThat(new ChatResult(mock.invoke(Requests.user("hi"))).completion().model()).isEqualTo("from-the-reply");

        mock.reset().alwaysReplies("hello");
        assertThat(new ChatResult(mock.invoke(Requests.user("gpt-5-mini", "hi"))).completion().model()).isEqualTo("gpt-5-mini");
    }
}
