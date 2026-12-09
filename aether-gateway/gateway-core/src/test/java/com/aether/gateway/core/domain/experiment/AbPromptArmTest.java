package com.aether.gateway.core.domain.experiment;

import com.aether.gateway.core.domain.PromptReference;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class AbPromptArmTest {

    @Test
    void anArmWithAPromptVersionRewritesTheClientsPromptReference() {
        AbArm arm = new AbArm("candidate", "chat-v1", 10, "3");

        assertThat(arm.promptReference("support@production")).isEqualTo("support@3");
    }

    @Test
    void anArmWithAPromptAliasRewritesToThatAlias() {
        AbArm arm = new AbArm("candidate", "chat-v1", 10, "candidate");

        assertThat(PromptReference.parse(arm.promptReference("support@production")))
                .isEqualTo(new PromptReference("support", Optional.of("candidate"), Optional.empty()));
    }

    @Test
    void anArmWithoutAPromptLeavesTheReferenceAlone() {
        AbArm arm = new AbArm("control", "chat-v1", 90);

        assertThat(arm.promptReference("support@production")).isEqualTo("support@production");
        assertThat(arm.prompt()).isEmpty();
    }
}
