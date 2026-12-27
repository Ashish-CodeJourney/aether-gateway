package com.aether.gateway.springai;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;

import java.util.List;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AetherEmbeddingModelTest {

    private static AetherEmbeddingModel embeddingModelOn(AetherTestGateway gateway) {
        return embeddingModelOn(gateway, EmbeddingOptions.builder().model("embed").build());
    }

    private static AetherEmbeddingModel embeddingModelOn(AetherTestGateway gateway, EmbeddingOptions defaults) {
        return AetherEmbeddingModel.builder().embeddings(gateway).defaultOptions(defaults).build();
    }

    @Test
    void embedsEachTextInOrder() {
        MockLlm primary = MockLlm.named("primary").embedsWith(text -> List.of((float) text.length(), 0.5f));
        AetherEmbeddingModel model = embeddingModelOn(AetherTestGateway.of(primary));

        List<float[]> vectors = model.embed(List.of("ab", "abcd"));

        assertThat(vectors).containsExactly(new float[] {2f, 0.5f}, new float[] {4f, 0.5f});
        assertThat(primary.embeddingRequests()).singleElement().satisfies(request -> {
            assertThat(request.model()).isEqualTo("embed");
            assertThat(request.inputs()).containsExactly("ab", "abcd");
            assertThat(request.dimensions()).isNull();
        });
    }

    @Test
    void embedsOneTextAndADocument() {
        MockLlm primary = MockLlm.named("primary").embedsWith(text -> List.of((float) text.length()));
        AetherEmbeddingModel model = embeddingModelOn(AetherTestGateway.of(primary));

        assertThat(model.embed("abc")).containsExactly(3f);
        assertThat(model.embed(new Document("abcde"))).containsExactly(5f);
    }

    @Test
    void reportsIndexUsageModelAndTheServingProvider() {
        MockLlm primary = MockLlm.named("primary").embeds(4);
        AetherEmbeddingModel model = embeddingModelOn(AetherTestGateway.of(primary));

        EmbeddingResponse response = model.call(new EmbeddingRequest(List.of("first text", "second text"), null));

        assertThat(response.getResults()).extracting(embedding -> embedding.getIndex()).containsExactly(0, 1);
        assertThat(response.getResults()).allSatisfy(embedding -> assertThat(embedding.getOutput()).hasSize(4));
        assertThat(response.getMetadata().getModel()).isEqualTo("embed");
        assertThat(response.getMetadata().getUsage().getPromptTokens()).isPositive();
        assertThat(response.getMetadata().getUsage().getCompletionTokens()).isZero();
        assertThat(response.getMetadata().getUsage().getTotalTokens()).isEqualTo(response.getMetadata().getUsage().getPromptTokens());
        assertThat(response.getMetadata().<String>get(AetherMetadata.PROVIDER)).isEqualTo("primary");
        assertThat(response.getMetadata().<List<String>>get(AetherMetadata.FAILOVER_CHAIN)).containsExactly("primary");
    }

    @Test
    void theRequestsOptionsReplaceTheDefaultsOneByOne() {
        MockLlm primary = MockLlm.named("primary").embeds(8);
        AetherEmbeddingModel model = embeddingModelOn(AetherTestGateway.of(primary),
                EmbeddingOptions.builder().model("embed").dimensions(8).build());

        model.call(new EmbeddingRequest(List.of("a"), EmbeddingOptions.builder().dimensions(3).build()));
        model.call(new EmbeddingRequest(List.of("b"), EmbeddingOptions.builder().model("embed-large").build()));

        assertThat(primary.embeddingRequests()).extracting(request -> request.model()).containsExactly("embed", "embed-large");
        assertThat(primary.embeddingRequests()).extracting(request -> request.dimensions()).containsExactly(3, 8);
    }

    @Test
    void configuredDimensionsAreKnownWithoutACall() {
        MockLlm primary = MockLlm.named("primary").embeds(8);
        AetherEmbeddingModel model = embeddingModelOn(AetherTestGateway.of(primary),
                EmbeddingOptions.builder().model("embed").dimensions(8).build());

        assertThat(model.dimensions()).isEqualTo(8);
        assertThat(primary.embeddingRequests()).isEmpty();
    }

    @Test
    void dimensionsThatAreNotConfiguredAreMeasuredWithOneCall() {
        MockLlm primary = MockLlm.named("primary").embeds(6);
        AetherEmbeddingModel model = embeddingModelOn(AetherTestGateway.of(primary));

        assertThat(model.dimensions()).isEqualTo(6);
        assertThat(model.dimensions()).isEqualTo(6);
        assertThat(primary.embeddingRequests()).hasSize(1);
    }

    @Test
    void failsOverToAProviderThatCanEmbed() {
        MockLlm chatOnly = MockLlm.named("chat-only");
        MockLlm down = MockLlm.named("down").embeddingsFail(Failure.serviceUnavailable());
        MockLlm embedder = MockLlm.named("embedder").embeds(4);
        AetherTestGateway gateway = AetherTestGateway.of(chatOnly, down, embedder);

        EmbeddingResponse response = embeddingModelOn(gateway).call(new EmbeddingRequest(List.of("a"), null));

        assertThat(response.getResult().getOutput()).hasSize(4);
        assertThat(response.getMetadata().<String>get(AetherMetadata.PROVIDER)).isEqualTo("embedder");
        assertThatAether(gateway).usedProvider("embedder").madeNoExternalProviderCalls();
    }

    @Test
    void everyEmbeddingProviderDownIsATransientFailure() {
        MockLlm primary = MockLlm.named("primary").embeddingsFail(Failure.serviceUnavailable());
        AetherEmbeddingModel model = embeddingModelOn(AetherTestGateway.of(primary));

        assertThatThrownBy(() -> model.embed("a"))
                .isInstanceOf(TransientAiException.class)
                .isInstanceOfSatisfying(AetherTransientAiException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo("no_healthy_provider"));
    }

    @Test
    void aRouteWithNoProviderThatCanEmbedIsNotTransient() {
        AetherEmbeddingModel model = embeddingModelOn(AetherTestGateway.of(MockLlm.named("chat-only")));

        assertThatThrownBy(() -> model.embed("a"))
                .isInstanceOf(NonTransientAiException.class)
                .isInstanceOfSatisfying(AetherNonTransientAiException.class,
                        failure -> assertThat(failure.errorCode()).isEqualTo("embeddings_not_supported"));
    }

    @Test
    void anEmbeddingWithNoModelAnywhereIsRefused() {
        MockLlm primary = MockLlm.named("primary").embeds(4);
        AetherEmbeddingModel model = embeddingModelOn(AetherTestGateway.of(primary), EmbeddingOptions.builder().build());

        assertThatIllegalArgumentException()
                .isThrownBy(() -> model.embed("a"))
                .withMessageContaining("aether.spring-ai.embedding.options.model");
        assertThat(primary.embeddingRequests()).isEmpty();
    }
}
