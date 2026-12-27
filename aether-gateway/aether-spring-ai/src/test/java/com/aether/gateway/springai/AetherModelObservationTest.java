package com.aether.gateway.springai;

import com.aether.gateway.starter.AetherAutoConfiguration;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.contextpropagation.ObservationThreadLocalAccessor;
import io.micrometer.observation.tck.TestObservationRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static com.aether.gateway.springai.Gateways.ROUTE;
import static io.micrometer.observation.tck.TestObservationRegistryAssert.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Spring AI's own model observations, so its dashboards and traces show Aether calls like any other model's. */
class AetherModelObservationTest {

    private static final String OPERATION = "gen_ai.client.operation";

    private static AetherChatModel observedChatModel(AetherTestGateway gateway, ObservationRegistry registry) {
        return AetherChatModel.builder().chat(gateway).stream(gateway)
                .defaultOptions(AetherChatOptions.builder().model(ROUTE).build())
                .observationRegistry(registry)
                .build();
    }

    @Test
    void aCallIsObservedWithItsRouteItsServedModelAndItsUsage() {
        TestObservationRegistry registry = TestObservationRegistry.create();
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("hi").usage(12, 4).model("gpt-4o-2024-08-06"));

        observedChatModel(AetherTestGateway.of(primary), registry).call(new Prompt("hello"));

        assertThat(registry).hasObservationWithNameEqualTo(OPERATION).that()
                .hasBeenStopped()
                .hasLowCardinalityKeyValue("gen_ai.operation.name", "chat")
                .hasLowCardinalityKeyValue("gen_ai.system", "aether")
                .hasLowCardinalityKeyValue("gen_ai.request.model", ROUTE)
                .hasLowCardinalityKeyValue("gen_ai.response.model", "gpt-4o-2024-08-06")
                .hasHighCardinalityKeyValue("gen_ai.usage.input_tokens", "12")
                .hasHighCardinalityKeyValue("gen_ai.usage.output_tokens", "4")
                .hasHighCardinalityKeyValue("gen_ai.response.finish_reasons", "[\"stop\"]");
    }

    @Test
    void aFailedCallIsObservedWithItsError() {
        TestObservationRegistry registry = TestObservationRegistry.create();
        MockLlm primary = MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable());
        AetherChatModel model = observedChatModel(AetherTestGateway.of(primary), registry);

        assertThatThrownBy(() -> model.call(new Prompt("hello"))).isInstanceOf(AetherTransientAiException.class);

        assertThat(registry).hasObservationWithNameEqualTo(OPERATION).that()
                .hasBeenStopped()
                .hasError()
                .assertThatError().isInstanceOf(AetherTransientAiException.class);
    }

    @Test
    void aStreamIsObservedUntilItEndsWithTheUsageOfItsLastChunk() {
        TestObservationRegistry registry = TestObservationRegistry.create();
        MockLlm primary = MockLlm.named("primary").alwaysReplies(
                Reply.text("one two three").usage(12, 3).streamedAs(Streaming.byWord()));

        observedChatModel(AetherTestGateway.of(primary), registry).stream(new Prompt("count")).blockLast(Duration.ofSeconds(10));

        assertThat(registry).hasObservationWithNameEqualTo(OPERATION).that()
                .hasBeenStopped()
                .hasLowCardinalityKeyValue("gen_ai.request.model", ROUTE)
                .hasHighCardinalityKeyValue("gen_ai.usage.input_tokens", "12")
                .hasHighCardinalityKeyValue("gen_ai.usage.output_tokens", "3")
                .hasHighCardinalityKeyValue("gen_ai.response.finish_reasons", "[\"stop\"]");
    }

    @Test
    void aFailedStreamIsObservedWithItsError() {
        TestObservationRegistry registry = TestObservationRegistry.create();
        MockLlm primary = MockLlm.named("primary").alwaysReplies(
                Reply.text("one two three").streamedAs(Streaming.byWord().dropAfter(1)));
        AetherChatModel model = observedChatModel(AetherTestGateway.of(primary), registry);

        assertThatThrownBy(() -> model.stream(new Prompt("count")).blockLast(Duration.ofSeconds(10)))
                .isInstanceOf(AetherTransientAiException.class);

        assertThat(registry).hasObservationWithNameEqualTo(OPERATION).that()
                .hasBeenStopped()
                .hasError()
                .assertThatError().isInstanceOf(AetherTransientAiException.class);
    }

    @Test
    void aStreamJoinsTheObservationItsSubscriberIsIn() {
        TestObservationRegistry registry = TestObservationRegistry.create();
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("one two").streamedAs(Streaming.byWord()));
        Observation request = Observation.start("http.server.requests", registry);

        observedChatModel(AetherTestGateway.of(primary), registry).stream(new Prompt("count"))
                .contextWrite(context -> context.put(ObservationThreadLocalAccessor.KEY, request))
                .blockLast(Duration.ofSeconds(10));
        request.stop();

        assertThat(registry).hasObservationWithNameEqualTo(OPERATION).that().hasParentObservationEqualTo(request);
    }

    @Test
    void aCancelledStreamStopsItsObservation() {
        TestObservationRegistry registry = TestObservationRegistry.create();
        MockLlm primary = MockLlm.named("primary").alwaysReplies(Reply.text("one two three").streamedAs(Streaming.byWord()));

        observedChatModel(AetherTestGateway.of(primary), registry).stream(new Prompt("count")).blockFirst(Duration.ofSeconds(10));

        assertThat(registry).hasObservationWithNameEqualTo(OPERATION).that().hasBeenStopped();
    }

    @Test
    void anEmbeddingIsObservedWithItsRouteAndItsUsage() {
        TestObservationRegistry registry = TestObservationRegistry.create();
        MockLlm primary = MockLlm.named("primary").embeds(4);
        AetherEmbeddingModel model = AetherEmbeddingModel.builder().embeddings(AetherTestGateway.of(primary))
                .defaultOptions(EmbeddingOptions.builder().model("embed").build())
                .observationRegistry(registry)
                .build();

        model.embed("a text of some length");

        assertThat(registry).hasObservationWithNameEqualTo(OPERATION).that()
                .hasBeenStopped()
                .hasLowCardinalityKeyValue("gen_ai.operation.name", "embedding")
                .hasLowCardinalityKeyValue("gen_ai.system", "aether")
                .hasLowCardinalityKeyValue("gen_ai.request.model", "embed")
                .hasHighCardinalityKeyValue("gen_ai.usage.input_tokens", "5");
    }

    @Test
    void theAutoConfigurationHandsTheApplicationsObservationRegistryToBothModels() {
        TestObservationRegistry registry = TestObservationRegistry.create();

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class, AetherSpringAiAutoConfiguration.class))
                .withBean(ObservationRegistry.class, () -> registry)
                .withPropertyValues("aether.spring-ai.chat.options.model=echo")
                .run(context -> {
                    context.getBean(ChatModel.class).call("hello");

                    assertThat(registry).hasObservationWithNameEqualTo(OPERATION).that()
                            .hasLowCardinalityKeyValue("gen_ai.operation.name", "chat")
                            .hasLowCardinalityKeyValue("gen_ai.request.model", "echo");
                    org.assertj.core.api.Assertions.assertThat(context).hasSingleBean(EmbeddingModel.class);
                });
    }
}
