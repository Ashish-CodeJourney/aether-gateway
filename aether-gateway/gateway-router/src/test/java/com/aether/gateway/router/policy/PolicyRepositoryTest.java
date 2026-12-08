package com.aether.gateway.router.policy;

import com.aether.gateway.core.domain.policy.PolicyDecision;
import com.aether.gateway.core.domain.policy.PolicyRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicyRepositoryTest {

    private static final String RULES = """
            mode: enforce
            rules:
              - id: research-aliases
                match:
                  keyTags: [team:research]
                  routeAliasNotIn: [research-small, research-large]
                action: deny
                reason: research keys may only use the research routes
              - id: temperature-cap
                match:
                  temperatureAbove: 1.2
                action: deny
                reason: temperature above 1.2 is not allowed
            """;

    @TempDir
    Path dir;

    private Path write(String yaml) throws IOException {
        return Files.writeString(dir.resolve("policies.yaml"), yaml);
    }

    private static PolicyRequest research(String alias) {
        return new PolicyRequest(Set.of("team:research"), alias, null);
    }

    @Test
    void loadsRulesFromTheFile() throws IOException {
        var repository = new PolicyRepository(write(RULES));

        assertThat(repository.current().evaluate(research("frontier")))
                .isEqualTo(new PolicyDecision.Denied("research-aliases", "research keys may only use the research routes"));
        assertThat(repository.current().evaluate(new PolicyRequest(Set.of(), "any", 1.5)))
                .isEqualTo(new PolicyDecision.Denied("temperature-cap", "temperature above 1.2 is not allowed"));
        assertThat(repository.current().evaluate(research("research-small"))).isEqualTo(new PolicyDecision.Allowed());
    }

    @Test
    void aMissingFileMeansNoRules() {
        var repository = new PolicyRepository(dir.resolve("absent.yaml"));

        assertThat(repository.current().rules()).isEmpty();
    }

    @Test
    void dryRunModeIsReadFromTheFile() throws IOException {
        var repository = new PolicyRepository(write(RULES.replace("mode: enforce", "mode: dry-run")));

        assertThat(repository.current().evaluate(research("frontier"))).isInstanceOf(PolicyDecision.WouldDeny.class);
    }

    @Test
    void reloadPicksUpAChangedFile() throws IOException {
        var path = write("rules: []");
        var repository = new PolicyRepository(path);

        write(RULES);
        repository.reload();

        assertThat(repository.current().rules()).hasSize(2);
    }

    @Test
    void anInvalidReloadIsRejectedAndThePreviousRulesStayInForce() throws IOException {
        var path = write(RULES);
        var repository = new PolicyRepository(path);

        write("""
                rules:
                  - id: broken
                    match:
                      temprature: 1.0
                    action: deny
                    reason: typo in the condition
                """);

        assertThatThrownBy(repository::reload)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("temprature");
        assertThat(repository.current().rules()).hasSize(2);
    }

    @Test
    void rejectsAnUnknownAction() throws IOException {
        var path = write(RULES.replace("action: deny\n    reason: temperature", "action: block\n    reason: temperature"));

        assertThatThrownBy(() -> new PolicyRepository(path)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("block");
    }

    @Test
    void rejectsAnUnknownMode() throws IOException {
        var path = write(RULES.replace("mode: enforce", "mode: maybe"));

        assertThatThrownBy(() -> new PolicyRepository(path)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("maybe");
    }

    @Test
    void rejectsMalformedYaml() throws IOException {
        var path = write("rules: [ {");

        assertThatThrownBy(() -> new PolicyRepository(path)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsADenyRuleWithoutAReason() throws IOException {
        var path = write("""
                rules:
                  - id: silent
                    match: {}
                    action: deny
                """);

        assertThatThrownBy(() -> new PolicyRepository(path)).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("silent");
    }
}
