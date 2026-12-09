package com.aether.gateway.core.domain.tiering;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class ModelTierClassifierTest {

    private static final ChatCompletionRequest REQUEST =
            new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "What is the capital of France?")), false);

    private static TierClassifier answering(TierModelClient client) {
        return ModelTierClassifier.unbound("tiny", Duration.ofMillis(200)).bind(client);
    }

    @Test
    void usesTheTierTheSmallModelNames() {
        assertThat(answering(request -> "cheap").classify(REQUEST)).isEqualTo(Tier.CHEAP);
        assertThat(answering(request -> " Strong.\n").classify(REQUEST)).isEqualTo(Tier.STRONG);
    }

    @Test
    void asksTheClassifierRouteAboutTheLatestUserMessageWithoutStreaming() {
        var asked = new AtomicReference<ChatCompletionRequest>();

        answering(request -> {
            asked.set(request);
            return "cheap";
        }).classify(REQUEST);

        assertThat(asked.get().model()).isEqualTo("tiny");
        assertThat(asked.get().stream()).isFalse();
        assertThat(asked.get().messages().getLast().content()).contains("What is the capital of France?");
    }

    @Test
    void anAnswerThatNamesNeitherTierFallsBackToTheStrongTier() {
        assertThat(answering(request -> "maybe").classify(REQUEST)).isEqualTo(Tier.STRONG);
    }

    @Test
    void aFailingClassifierModelFallsBackToTheStrongTier() {
        assertThat(answering(request -> {
            throw new IllegalStateException("provider down");
        }).classify(REQUEST)).isEqualTo(Tier.STRONG);
    }

    @Test
    void aClassifierModelSlowerThanTheBudgetFallsBackToTheStrongTierWithinTheBudget() {
        long started = System.nanoTime();

        Tier tier = answering(request -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "cheap";
        }).classify(REQUEST);

        assertThat(tier).isEqualTo(Tier.STRONG);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
    }

    @Test
    void anUnboundClassifierFallsBackToTheStrongTier() {
        assertThat(ModelTierClassifier.unbound("tiny", Duration.ofMillis(200)).classify(REQUEST)).isEqualTo(Tier.STRONG);
    }

    @Test
    void theSelectorBindsTheClientItIsGiven() {
        var policy = new TierPolicy("smart-cheap", "smart-strong", TierMode.ACTIVE, ModelTierClassifier.unbound("tiny", Duration.ofMillis(200)));

        var decision = TierSelector.decide(policy, REQUEST, Optional.empty(), request -> "cheap");

        assertThat(decision.effective()).isEqualTo(Tier.CHEAP);
    }

    @Test
    void aForcedTierSkipsTheModelCall() {
        var policy = new TierPolicy("smart-cheap", "smart-strong", TierMode.ACTIVE, ModelTierClassifier.unbound("tiny", Duration.ofMillis(200)));
        var calls = new java.util.concurrent.atomic.AtomicInteger();

        var decision = TierSelector.decide(policy, REQUEST, Optional.of(Tier.CHEAP), request -> {
            calls.incrementAndGet();
            return "strong";
        });

        assertThat(calls).hasValue(0);
        assertThat(decision).isEqualTo(new TierDecision(Tier.CHEAP, Tier.CHEAP, "smart-cheap", TierDecision.Source.OVERRIDE));
    }

    @Test
    void shadowModeStillAsksTheModel() {
        var policy = new TierPolicy("smart-cheap", "smart-strong", TierMode.SHADOW, ModelTierClassifier.unbound("tiny", Duration.ofMillis(200)));

        var decision = TierSelector.decide(policy, REQUEST, Optional.empty(), request -> "cheap");

        assertThat(decision.classified()).isEqualTo(Tier.CHEAP);
        assertThat(decision.effective()).isEqualTo(Tier.STRONG);
    }

    @Test
    void theHeuristicClassifierIgnoresAnyClient() {
        TierClassifier heuristic = HeuristicTierClassifier.defaults();

        assertThat(heuristic.bind(request -> "strong")).isSameAs(heuristic);
    }
}
