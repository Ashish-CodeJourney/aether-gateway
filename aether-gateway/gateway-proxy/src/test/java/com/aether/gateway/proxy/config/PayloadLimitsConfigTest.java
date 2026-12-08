package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.port.PayloadLimitsPort;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class PayloadLimitsConfigTest {

    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000035";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PayloadLimitsConfig.class);

    @Test
    void noConfigurationMeansNoLimits() {
        runner.run(context -> assertThat(context.getBean(PayloadLimitsPort.class).limitsFor(KEY_ID)).isEqualTo(PayloadLimits.NONE));
    }

    @Test
    void defaultsApplyToEveryKeyAndToAnonymousTraffic() {
        runner.withPropertyValues(
                        "aether.payload-limits.default.max-tool-result-bytes=65536",
                        "aether.payload-limits.default.max-messages=60",
                        "aether.payload-limits.default.action=trim",
                        "aether.payload-limits.default.keep-recent-turns=3")
                .run(context -> {
                    PayloadLimits expected = new PayloadLimits(65536, 60, PayloadLimits.OverLimitAction.TRIM, 3);
                    PayloadLimitsPort port = context.getBean(PayloadLimitsPort.class);
                    assertThat(port.limitsFor(KEY_ID)).isEqualTo(expected);
                    assertThat(port.limitsFor(null)).isEqualTo(expected);
                });
    }

    @Test
    void aKeyOverrideReplacesTheDefaultsForThatKeyOnly() {
        runner.withPropertyValues(
                        "aether.payload-limits.default.max-tool-result-bytes=1000",
                        "aether.payload-limits.keys." + KEY_ID + ".max-tool-result-bytes=200000",
                        "aether.payload-limits.keys." + KEY_ID + ".action=reject")
                .run(context -> {
                    PayloadLimitsPort port = context.getBean(PayloadLimitsPort.class);
                    assertThat(port.limitsFor(KEY_ID)).isEqualTo(new PayloadLimits(200000, null, PayloadLimits.OverLimitAction.REJECT, 0));
                    assertThat(port.limitsFor("another-key").maxToolResultBytes()).isEqualTo(1000);
                });
    }

    @Test
    void aNegativeLimitFailsStartup() {
        runner.withPropertyValues("aether.payload-limits.default.max-tool-result-bytes=-1")
                .run(context -> assertThat(context).hasFailed());
    }
}
