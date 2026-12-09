package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.policy.ForcedParameters;
import com.aether.gateway.core.domain.policy.PolicyEffect;
import com.aether.gateway.core.domain.policy.PolicyMatch;
import com.aether.gateway.core.domain.policy.PolicyRule;
import com.aether.gateway.core.domain.policy.PolicySet;
import com.aether.gateway.core.port.PolicyPort;
import com.aether.gateway.core.port.PolicyReloadUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class PoliciesControllerTest {

    private static final PolicySet RESEARCH_ONLY = new PolicySet(List.of(new PolicyRule("research-aliases",
            new PolicyMatch(Set.of("team:research"), Set.of(), Set.of("research-small"), null), PolicyEffect.DENY,
            "research keys may only use the research routes")), false);

    private static WebTestClient clientFor(PolicyReloadUseCase reload, PolicyPort policies) {
        return WebTestClient.bindToController(new PoliciesController(reload, policies, Schedulers.immediate())).build();
    }

    @Test
    void reloadsThePoliciesWithoutARestart() {
        var reloads = new AtomicInteger();

        clientFor(reloads::incrementAndGet, () -> PolicySet.EMPTY).post()
                .uri("/admin/policies/reload")
                .exchange()
                .expectStatus().isOk();

        assertThat(reloads.get()).isEqualTo(1);
    }

    @Test
    void anInvalidFileIsABadRequestNamingTheProblem() {
        PolicyReloadUseCase failing = () -> {
            throw new IllegalArgumentException("Invalid policies in /config/policies.yaml: rule 'x' has unknown action 'block'");
        };

        clientFor(failing, () -> PolicySet.EMPTY).post()
                .uri("/admin/policies/reload")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody(String.class)
                .value(body -> assertThat(body).contains("unknown action 'block'"));
    }

    @Test
    void testEvaluatesASampleRequestAgainstTheRulesInForce() {
        clientFor(() -> { }, () -> RESEARCH_ONLY).get()
                .uri("/admin/policies/test?keyTags=team:research,env:prod&routeAlias=frontier&temperature=0.7")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.decision").isEqualTo("deny")
                .jsonPath("$.ruleId").isEqualTo("research-aliases")
                .jsonPath("$.reason").isEqualTo("research keys may only use the research routes");
    }

    @Test
    void testReportsAnAllowedRequest() {
        clientFor(() -> { }, () -> RESEARCH_ONLY).get()
                .uri("/admin/policies/test?keyTags=team:research&routeAlias=research-small")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.decision").isEqualTo("allow")
                .jsonPath("$.ruleId").doesNotExist();
    }

    @Test
    void testReportsADryRunMatch() {
        var dryRun = new PolicySet(RESEARCH_ONLY.rules(), true);

        clientFor(() -> { }, () -> dryRun).get()
                .uri("/admin/policies/test?keyTags=team:research&routeAlias=frontier")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.decision").isEqualTo("would-deny")
                .jsonPath("$.ruleId").isEqualTo("research-aliases");
    }

    @Test
    void testMatchesOnProvidersParametersAndReportsForcedValues() {
        var policies = new PolicySet(List.of(
                new PolicyRule("cap", PolicyMatch.builder().maxTokensAbove(1000).build(),
                        PolicyEffect.FORCE, null, new ForcedParameters(null, 1000, null)),
                new PolicyRule("eu", PolicyMatch.builder().regionsNotIn(Set.of("eu")).build(), PolicyEffect.DENY, "EU only")),
                false, Map.of("bedrock-eu", "eu"));

        clientFor(() -> { }, () -> policies).get()
                .uri("/admin/policies/test?routeAlias=chat&providers=bedrock-eu&models=claude&maxTokens=4000&topP=0.5")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.decision").isEqualTo("allow")
                .jsonPath("$.forcedBy[0]").isEqualTo("cap")
                .jsonPath("$.forced.maxTokens").isEqualTo(1000);

        clientFor(() -> { }, () -> policies).get()
                .uri("/admin/policies/test?routeAlias=chat&providers=bedrock-eu,openai")
                .exchange()
                .expectBody()
                .jsonPath("$.decision").isEqualTo("deny")
                .jsonPath("$.ruleId").isEqualTo("eu");
    }

    @Test
    void listsTheRulesInForce() {
        clientFor(() -> { }, () -> new PolicySet(RESEARCH_ONLY.rules(), true, Map.of("openai", "us"))).get()
                .uri("/admin/policies")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.mode").isEqualTo("dry-run")
                .jsonPath("$.providerRegions.openai").isEqualTo("us")
                .jsonPath("$.rules[0].id").isEqualTo("research-aliases")
                .jsonPath("$.rules[0].action").isEqualTo("deny")
                .jsonPath("$.rules[0].reason").isEqualTo("research keys may only use the research routes")
                .jsonPath("$.rules[0].match.keyTags[0]").isEqualTo("team:research");
    }
}
