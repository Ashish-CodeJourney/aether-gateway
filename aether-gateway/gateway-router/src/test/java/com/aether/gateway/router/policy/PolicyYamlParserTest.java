package com.aether.gateway.router.policy;

import com.aether.gateway.core.domain.policy.ForcedParameters;
import com.aether.gateway.core.domain.policy.PolicyDecision;
import com.aether.gateway.core.domain.policy.PolicyRequest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicyYamlParserTest {

    private final PolicyYamlParser parser = new PolicyYamlParser();

    private static final String RESIDENCY_AND_FORCE = """
            providerRegions:
              bedrock-eu: eu
              openai: us
            rules:
              - id: cap-tokens
                match:
                  maxTokensAbove: 4096
                action: force
                set:
                  max_tokens: 4096
                  temperature: 0.7
                  top_p: 0.9
              - id: eu-residency
                match:
                  keyTags: [data:eu]
                  regionNotIn: [eu]
                action: deny
                reason: EU keys must stay on EU providers
              - id: no-ollama
                match:
                  provider: ollama
                  providerNotIn: [anthropic]
                  model: [llama3]
                  region: [local]
                  topPAbove: 0.99
                action: deny
                reason: no local models
            """;

    private static PolicyRequest request(Set<String> tags, Integer maxTokens, Set<String> providers) {
        return new PolicyRequest(tags, "chat", null, maxTokens, null, providers, Set.of("m"));
    }

    @Test
    void readsProviderRegionsAndUsesThemForResidencyRules() {
        var policies = parser.parse(RESIDENCY_AND_FORCE);

        assertThat(policies.providerRegions()).isEqualTo(Map.of("bedrock-eu", "eu", "openai", "us"));
        assertThat(policies.evaluate(request(Set.of("data:eu"), null, Set.of("bedrock-eu", "openai"))))
                .isEqualTo(new PolicyDecision.Denied("eu-residency", "EU keys must stay on EU providers"));
        assertThat(policies.evaluate(request(Set.of("data:eu"), null, Set.of("bedrock-eu")))).isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void readsForceRulesWithTheParametersTheySet() {
        var policies = parser.parse(RESIDENCY_AND_FORCE);

        assertThat(policies.evaluate(request(Set.of(), 8000, Set.of("openai"))))
                .isEqualTo(new PolicyDecision.Allowed(new ForcedParameters(0.7, 4096, 0.9), List.of("cap-tokens")));
    }

    @Test
    void readsEveryMatchCondition() {
        var match = parser.parse(RESIDENCY_AND_FORCE).rules().get(2).match();

        assertThat(match.providers()).containsExactly("ollama");
        assertThat(match.providersNotIn()).containsExactly("anthropic");
        assertThat(match.models()).containsExactly("llama3");
        assertThat(match.regions()).containsExactly("local");
        assertThat(match.topPAbove()).isEqualTo(0.99);
    }

    @Test
    void rejectsUnknownForcedParameters() {
        assertThatThrownBy(() -> parser.parse("""
                rules:
                  - id: f
                    action: force
                    set:
                      presence_penalty: 1
                """)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("presence_penalty");
    }

    @Test
    void rejectsAForceRuleWithoutParameters() {
        assertThatThrownBy(() -> parser.parse("""
                rules:
                  - id: f
                    action: force
                """)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'f'");
    }

    @Test
    void rejectsANonNumericLimit() {
        assertThatThrownBy(() -> parser.parse("""
                rules:
                  - id: n
                    match:
                      maxTokensAbove: lots
                    action: deny
                    reason: r
                """)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maxTokensAbove");
    }

    @Test
    void rejectsUnknownTopLevelFields() {
        assertThatThrownBy(() -> parser.parse("""
                regions:
                  a: b
                """)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("regions");
    }
}
