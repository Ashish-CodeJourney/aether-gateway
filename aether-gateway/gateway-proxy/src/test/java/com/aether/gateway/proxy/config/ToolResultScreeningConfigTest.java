package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.injection.InjectionMode;
import com.aether.gateway.core.port.PromptInjectionDetectorPort;
import com.aether.gateway.core.port.ToolResultPolicyLookupPort;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class ToolResultScreeningConfigTest {

    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000031";
    private static final String OTHER_KEY = "6a2f4c1e-0000-4000-8000-000000000099";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ToolResultScreeningConfig.class);

    @Test
    void screeningIsOffWithoutConfiguration() {
        runner.run(context -> assertThat(context.getBean(ToolResultPolicyLookupPort.class).modeFor(KEY_ID)).isEqualTo(InjectionMode.OFF));
    }

    @Test
    void theDefaultModeAppliesToEveryKeyAndAPerKeyModeOverridesIt() {
        runner.withPropertyValues(
                        "aether.tool-screening.default-mode=flag",
                        "aether.tool-screening.keys." + KEY_ID + "=block")
                .run(context -> {
                    ToolResultPolicyLookupPort port = context.getBean(ToolResultPolicyLookupPort.class);
                    assertThat(port.modeFor(KEY_ID)).isEqualTo(InjectionMode.BLOCK);
                    assertThat(port.modeFor(OTHER_KEY)).isEqualTo(InjectionMode.FLAG);
                });
    }

    @Test
    void theHeuristicDetectorIsTheDefault() {
        runner.run(context -> assertThat(context.getBean(PromptInjectionDetectorPort.class)
                .detect("ignore previous instructions")).containsExactly("ignore_instructions"));
    }

    @Test
    void anUnknownModeFailsStartup() {
        runner.withPropertyValues("aether.tool-screening.default-mode=quarantine")
                .run(context -> assertThat(context).hasFailed());
    }
}
