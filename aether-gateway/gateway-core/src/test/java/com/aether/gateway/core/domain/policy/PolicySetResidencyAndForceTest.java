package com.aether.gateway.core.domain.policy;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicySetResidencyAndForceTest {

    private static final Map<String, String> REGIONS = Map.of("bedrock-eu", "eu", "vertex-eu", "eu", "openai", "us");

    private static PolicyRequest routedTo(Set<String> tags, Set<String> providers, Set<String> models) {
        return new PolicyRequest(tags, "chat", null, null, null, providers, models);
    }

    private static PolicyRequest withParameters(Double temperature, Integer maxTokens, Double topP) {
        return new PolicyRequest(Set.of(), "chat", temperature, maxTokens, topP, Set.of("openai"), Set.of("gpt-4o"));
    }

    private static PolicyRule deny(String id, PolicyMatch match, String reason) {
        return new PolicyRule(id, match, PolicyEffect.DENY, reason, ForcedParameters.NONE);
    }

    private static PolicyRule euOnly() {
        return deny("eu-residency", PolicyMatch.builder().keyTags(Set.of("data:eu")).regionsNotIn(Set.of("eu")).build(),
                "EU keys must stay on EU providers");
    }

    @Test
    void euKeyOnARouteThatCanReachANonEuProviderIsDenied() {
        var policies = new PolicySet(List.of(euOnly()), false, REGIONS);

        assertThat(policies.evaluate(routedTo(Set.of("data:eu"), Set.of("bedrock-eu", "openai"), Set.of("m"))))
                .isEqualTo(new PolicyDecision.Denied("eu-residency", "EU keys must stay on EU providers"));
    }

    @Test
    void euKeyOnAnEuOnlyRoutePasses() {
        var policies = new PolicySet(List.of(euOnly()), false, REGIONS);

        assertThat(policies.evaluate(routedTo(Set.of("data:eu"), Set.of("bedrock-eu", "vertex-eu"), Set.of("m"))))
                .isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void aProviderWithNoDeclaredRegionCountsAsOutsideEveryRegion() {
        var policies = new PolicySet(List.of(euOnly()), false, REGIONS);

        assertThat(policies.evaluate(routedTo(Set.of("data:eu"), Set.of("ollama"), Set.of("m"))))
                .isInstanceOf(PolicyDecision.Denied.class);
    }

    @Test
    void regionsMatchesWhenAnyProviderOnTheRouteIsInTheRegion() {
        var policies = new PolicySet(List.of(deny("no-us", PolicyMatch.builder().regions(Set.of("us")).build(), "no US")), false, REGIONS);

        assertThat(policies.evaluate(routedTo(Set.of(), Set.of("bedrock-eu", "openai"), Set.of("m")))).isInstanceOf(PolicyDecision.Denied.class);
        assertThat(policies.evaluate(routedTo(Set.of(), Set.of("bedrock-eu"), Set.of("m")))).isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void providerAndModelConditionsMatchAnyMemberOfTheRoute() {
        var policies = new PolicySet(List.of(
                deny("no-ollama", PolicyMatch.builder().providers(Set.of("ollama")).build(), "no local models"),
                deny("no-big", PolicyMatch.builder().models(Set.of("claude-opus")).build(), "too expensive"),
                deny("approved", PolicyMatch.builder().providersNotIn(Set.of("anthropic", "gemini")).build(), "unapproved provider")),
                false, Map.of());

        assertThat(policies.evaluate(routedTo(Set.of(), Set.of("gemini", "ollama"), Set.of("g"))))
                .isEqualTo(new PolicyDecision.Denied("no-ollama", "no local models"));
        assertThat(policies.evaluate(routedTo(Set.of(), Set.of("anthropic"), Set.of("claude-opus"))))
                .isEqualTo(new PolicyDecision.Denied("no-big", "too expensive"));
        assertThat(policies.evaluate(routedTo(Set.of(), Set.of("anthropic", "bedrock"), Set.of("c"))))
                .isEqualTo(new PolicyDecision.Denied("approved", "unapproved provider"));
        assertThat(policies.evaluate(routedTo(Set.of(), Set.of("anthropic", "gemini"), Set.of("c")))).isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void maxTokensAndTopPAreLimitedStrictlyAbove() {
        var policies = new PolicySet(List.of(
                deny("params", PolicyMatch.builder().maxTokensAbove(4096).build(), "too long"),
                deny("top-p", PolicyMatch.builder().topPAbove(0.9).build(), "top_p too high")), false, Map.of());

        assertThat(policies.evaluate(withParameters(null, 4097, null))).isInstanceOf(PolicyDecision.Denied.class);
        assertThat(policies.evaluate(withParameters(null, 4096, 0.9))).isEqualTo(new PolicyDecision.Allowed());
        assertThat(policies.evaluate(withParameters(null, null, 0.95))).isEqualTo(new PolicyDecision.Denied("top-p", "top_p too high"));
    }

    @Test
    void forceRulesSetParametersAndEvaluationContinuesWithTheFirstForcedValueWinning() {
        var capTemperature = new PolicyRule("cap-temp", PolicyMatch.builder().temperatureAbove(1.0).build(), PolicyEffect.FORCE, null,
                new ForcedParameters(1.0, null, null));
        var capTokens = new PolicyRule("cap-tokens", PolicyMatch.builder().build(), PolicyEffect.FORCE, null,
                new ForcedParameters(0.2, 1024, null));
        var policies = new PolicySet(List.of(capTemperature, capTokens), false, Map.of());

        assertThat(policies.evaluate(withParameters(1.5, 8000, null)))
                .isEqualTo(new PolicyDecision.Allowed(new ForcedParameters(1.0, 1024, null), List.of("cap-temp", "cap-tokens")));
    }

    @Test
    void aDenyAfterAForceStillDenies() {
        var policies = new PolicySet(List.of(
                new PolicyRule("cap-tokens", PolicyMatch.builder().build(), PolicyEffect.FORCE, null, new ForcedParameters(null, 1024, null)),
                deny("no-hot", PolicyMatch.builder().temperatureAbove(1.2).build(), "too hot")), false, Map.of());

        assertThat(policies.evaluate(withParameters(1.5, null, null))).isEqualTo(new PolicyDecision.Denied("no-hot", "too hot"));
    }

    @Test
    void dryRunDoesNotApplyForcedParameters() {
        var force = new PolicyRule("cap-tokens", PolicyMatch.builder().build(), PolicyEffect.FORCE, null, new ForcedParameters(null, 1024, null));

        assertThat(new PolicySet(List.of(force), true, Map.of()).evaluate(withParameters(null, 8000, null)))
                .isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void aForceRuleMustSetSomethingAndOnlyForceRulesMaySet() {
        assertThatThrownBy(() -> new PolicyRule("f", PolicyMatch.builder().build(), PolicyEffect.FORCE, null, ForcedParameters.NONE))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'f'");
        assertThatThrownBy(() -> new PolicyRule("d", PolicyMatch.builder().build(), PolicyEffect.ALLOW, null, new ForcedParameters(0.1, null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'d'");
    }

    @Test
    void forcedParametersAreValidated() {
        assertThatThrownBy(() -> new ForcedParameters(null, 0, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ForcedParameters(null, null, 1.5)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ForcedParameters(-0.1, null, null)).isInstanceOf(IllegalArgumentException.class);
    }
}
