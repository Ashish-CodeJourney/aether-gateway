package com.aether.gateway.core.domain.tiering;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TierSelectorTest {

    private static final ChatCompletionRequest REQUEST =
            new ChatCompletionRequest("smart", List.of(new ChatMessage("user", "hi")), false);

    private static TierPolicy classifyingAs(Tier tier, TierMode mode) {
        return new TierPolicy("smart-cheap", "smart-strong", mode, request -> tier);
    }

    @Test
    void activeModeRoutesToTheTierTheClassifierChose() {
        var decision = TierSelector.decide(classifyingAs(Tier.CHEAP, TierMode.ACTIVE), REQUEST, Optional.empty());

        assertThat(decision).isEqualTo(new TierDecision(Tier.CHEAP, Tier.CHEAP, "smart-cheap", TierDecision.Source.CLASSIFIER));
    }

    @Test
    void shadowModeRecordsTheClassifierChoiceButStillUsesTheStrongTier() {
        var decision = TierSelector.decide(classifyingAs(Tier.CHEAP, TierMode.SHADOW), REQUEST, Optional.empty());

        assertThat(decision).isEqualTo(new TierDecision(Tier.CHEAP, Tier.STRONG, "smart-strong", TierDecision.Source.SHADOW));
    }

    @Test
    void aForcedTierWinsOverTheClassifier() {
        var decision = TierSelector.decide(classifyingAs(Tier.CHEAP, TierMode.ACTIVE), REQUEST, Optional.of(Tier.STRONG));

        assertThat(decision).isEqualTo(new TierDecision(Tier.CHEAP, Tier.STRONG, "smart-strong", TierDecision.Source.OVERRIDE));
    }

    @Test
    void aForcedTierIsHonouredInShadowModeToo() {
        var decision = TierSelector.decide(classifyingAs(Tier.STRONG, TierMode.SHADOW), REQUEST, Optional.of(Tier.CHEAP));

        assertThat(decision).isEqualTo(new TierDecision(Tier.STRONG, Tier.CHEAP, "smart-cheap", TierDecision.Source.OVERRIDE));
    }

    @Test
    void aClassifierFailureFallsBackToTheStrongTier() {
        var failing = new TierPolicy("smart-cheap", "smart-strong", TierMode.ACTIVE, request -> {
            throw new IllegalStateException("boom");
        });

        var decision = TierSelector.decide(failing, REQUEST, Optional.empty());

        assertThat(decision).isEqualTo(new TierDecision(Tier.STRONG, Tier.STRONG, "smart-strong", TierDecision.Source.CLASSIFIER));
    }

    @Test
    void theOverrideHeaderAcceptsCheapAndStrongCaseInsensitively() {
        assertThat(Tier.fromHeader("Cheap")).contains(Tier.CHEAP);
        assertThat(Tier.fromHeader("STRONG")).contains(Tier.STRONG);
        assertThat(Tier.fromHeader(null)).isEmpty();
    }

    @Test
    void anUnknownOverrideValueIsRejected() {
        assertThatThrownBy(() -> Tier.fromHeader("medium")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void tiersRenderInLowerCaseForHeadersAndMetrics() {
        assertThat(Tier.CHEAP.label()).isEqualTo("cheap");
        assertThat(classifyingAs(Tier.CHEAP, TierMode.ACTIVE).aliasFor(Tier.STRONG)).isEqualTo("smart-strong");
    }
}
