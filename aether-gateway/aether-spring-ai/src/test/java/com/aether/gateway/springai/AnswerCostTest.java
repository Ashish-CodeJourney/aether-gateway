package com.aether.gateway.springai;

import com.aether.gateway.core.domain.ChainMember;
import com.aether.gateway.core.domain.ModelPricing;
import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.domain.cost.CostEstimate;
import com.aether.gateway.core.domain.cost.CostEstimator;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.Reply;
import com.aether.gateway.testkit.Streaming;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingOptions;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static com.aether.gateway.springai.Gateways.chatModelOn;
import static org.assertj.core.api.Assertions.assertThat;

/** A Spring AI response says what it takes to price it, and is priced in one call. */
class AnswerCostTest {

    /** One dollar per million tokens in and two per million out, for everything but the model "unlisted". */
    private static final CostEstimator COSTS = new CostEstimator((provider, model) -> "unlisted".equals(model)
            ? Optional.empty()
            : Optional.of(new ModelPricing(provider, model, new BigDecimal("1.00"), new BigDecimal("2.00"))));

    private static final Reply REPLY = Reply.text("Refunds take five days").model("a-dated-snapshot").usage(1_000, 500);

    private static AetherTestGateway failingOverTo(String upstreamModel) {
        return AetherTestGateway.builder()
                .providers(MockLlm.named("primary").alwaysFails(Failure.serviceUnavailable()),
                        MockLlm.named("fallback").alwaysReplies(REPLY.streamedAs(Streaming.byWord())))
                .route(new RouteConfig(Gateways.ROUTE, List.of(new ChainMember("primary", "small", null), new ChainMember("fallback", upstreamModel, null))))
                .build();
    }

    @Test
    void aResponseNamesTheModelTheServingProviderWasCalledWith() {
        ChatResponse response = chatModelOn(failingOverTo("large")).call(new Prompt("hello"));

        assertThat(response.getMetadata().<String>get(AetherMetadata.PROVIDER)).isEqualTo("fallback");
        assertThat(response.getMetadata().<String>get(AetherMetadata.MODEL)).isEqualTo("large");
        assertThat(response.getMetadata().<Boolean>get(AetherMetadata.CACHE_HIT)).isFalse();
        assertThat(response.getMetadata().getModel()).isEqualTo("a-dated-snapshot");
        assertThat(AetherMetadata.estimatedCost(response, COSTS).amountUsd())
                .hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.002"));
    }

    @Test
    void theLastResponseOfAStreamIsPricedTheSameWay() {
        List<ChatResponse> responses = chatModelOn(failingOverTo("large")).stream(new Prompt("hello")).collectList().block(Duration.ofSeconds(5));

        ChatResponse last = responses.getLast();
        assertThat(last.getMetadata().<String>get(AetherMetadata.MODEL)).isEqualTo("large");
        assertThat(last.getMetadata().<Boolean>get(AetherMetadata.CACHE_HIT)).isFalse();
        assertThat(AetherMetadata.estimatedCost(last, COSTS).amountUsd())
                .hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.002"));
        assertThat(AetherMetadata.estimatedCost(responses.getFirst(), COSTS)).isInstanceOf(CostEstimate.Unknown.class);
    }

    @Test
    void aModelWithNoPriceHasAnUnknownCost() {
        ChatResponse response = chatModelOn(failingOverTo("unlisted")).call(new Prompt("hello"));

        assertThat(AetherMetadata.estimatedCost(response, COSTS).amountUsd()).isEmpty();
    }

    @Test
    void aResponseOfAnotherChatModelHasAnUnknownCost() {
        assertThat(AetherMetadata.estimatedCost(new ChatResponse(List.of()), COSTS).amountUsd()).isEmpty();
    }

    @Test
    void theResponseChatClientReturnsIsPriced() {
        ChatResponse response = ChatClient.create(chatModelOn(failingOverTo("large"))).prompt().user("hello").call().chatResponse();

        assertThat(AetherMetadata.estimatedCost(response, COSTS).amountUsd())
                .hasValueSatisfying(usd -> assertThat(usd).isEqualByComparingTo("0.002"));
    }

    @Test
    void anEmbeddingResponseNamesTheModelToo() {
        AetherTestGateway gateway = AetherTestGateway.builder()
                .providers(MockLlm.named("primary").embeds(4)).route(new RouteConfig("embed", List.of(new ChainMember("primary", "embed-small", null)))).build();

        EmbeddingResponse response = AetherEmbeddingModel.builder().embeddings(gateway).build()
                .call(new EmbeddingRequest(List.of("a"), EmbeddingOptions.builder().model("embed").build()));

        assertThat(response.getMetadata().<String>get(AetherMetadata.MODEL)).isEqualTo("embed-small");
    }
}
