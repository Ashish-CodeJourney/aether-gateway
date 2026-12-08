package com.aether.gateway.core.domain.policy;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicySetTest {

    private static PolicyRequest request(Set<String> tags, String alias, Double temperature) {
        return new PolicyRequest(tags, alias, temperature);
    }

    private static PolicyMatch anything() {
        return new PolicyMatch(Set.of(), Set.of(), Set.of(), null);
    }

    private static PolicyRule researchAliasesOnly() {
        return new PolicyRule("research-aliases",
                new PolicyMatch(Set.of("team:research"), Set.of(), Set.of("research-small", "research-large"), null),
                PolicyEffect.DENY, "research keys may only use the research routes");
    }

    private static PolicyRule temperatureCap() {
        return new PolicyRule("temperature-cap",
                new PolicyMatch(Set.of(), Set.of(), Set.of(), 1.2), PolicyEffect.DENY, "temperature above 1.2 is not allowed");
    }

    @Test
    void noRulesAllowsEverything() {
        assertThat(PolicySet.EMPTY.evaluate(request(Set.of(), "any", 2.0))).isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void taggedKeyOutsideItsAllowedAliasesIsDeniedWithTheRuleIdAndReason() {
        var policies = new PolicySet(List.of(researchAliasesOnly()), false);

        assertThat(policies.evaluate(request(Set.of("team:research"), "frontier", null)))
                .isEqualTo(new PolicyDecision.Denied("research-aliases", "research keys may only use the research routes"));
    }

    @Test
    void taggedKeyOnAnAllowedAliasPasses() {
        var policies = new PolicySet(List.of(researchAliasesOnly()), false);

        assertThat(policies.evaluate(request(Set.of("team:research", "env:prod"), "research-small", null)))
                .isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void keyWithoutTheTagIsNotAffected() {
        var policies = new PolicySet(List.of(researchAliasesOnly()), false);

        assertThat(policies.evaluate(request(Set.of("team:sales"), "frontier", null))).isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void temperatureStrictlyAboveTheLimitIsDeniedButTheLimitItselfPasses() {
        var policies = new PolicySet(List.of(temperatureCap()), false);

        assertThat(policies.evaluate(request(Set.of(), "any", 1.3))).isInstanceOf(PolicyDecision.Denied.class);
        assertThat(policies.evaluate(request(Set.of(), "any", 1.2))).isEqualTo(new PolicyDecision.Allowed());
        assertThat(policies.evaluate(request(Set.of(), "any", null))).isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void ruleCanTargetSpecificAliases() {
        var rule = new PolicyRule("no-legacy", new PolicyMatch(Set.of(), Set.of("legacy"), Set.of(), null), PolicyEffect.DENY, "retired");
        var policies = new PolicySet(List.of(rule), false);

        assertThat(policies.evaluate(request(Set.of(), "legacy", null))).isInstanceOf(PolicyDecision.Denied.class);
        assertThat(policies.evaluate(request(Set.of(), "current", null))).isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void firstMatchingRuleWinsSoAnAllowRuleCanExemptKeysFromLaterDenials() {
        var exempt = new PolicyRule("ops-exempt", new PolicyMatch(Set.of("team:ops"), Set.of(), Set.of(), null), PolicyEffect.ALLOW, null);
        var policies = new PolicySet(List.of(exempt, temperatureCap()), false);

        assertThat(policies.evaluate(request(Set.of("team:ops"), "any", 1.9))).isEqualTo(new PolicyDecision.Allowed());
        assertThat(policies.evaluate(request(Set.of("team:sales"), "any", 1.9)))
                .isEqualTo(new PolicyDecision.Denied("temperature-cap", "temperature above 1.2 is not allowed"));
    }

    @Test
    void dryRunReportsTheRuleThatWouldHaveDeniedWithoutDenying() {
        var policies = new PolicySet(List.of(temperatureCap()), true);

        assertThat(policies.evaluate(request(Set.of(), "any", 1.5)))
                .isEqualTo(new PolicyDecision.WouldDeny("temperature-cap", "temperature above 1.2 is not allowed"));
    }

    @Test
    void ruleIdsMustBeUnique() {
        assertThatThrownBy(() -> new PolicySet(List.of(temperatureCap(), temperatureCap()), false))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("temperature-cap");
    }

    @Test
    void denyRuleNeedsAReason() {
        assertThatThrownBy(() -> new PolicyRule("x", anything(), PolicyEffect.DENY, " "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ruleNeedsAnId() {
        assertThatThrownBy(() -> new PolicyRule("", anything(), PolicyEffect.ALLOW, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
