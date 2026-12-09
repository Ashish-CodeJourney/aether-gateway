package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.PayloadLimits;
import com.aether.gateway.core.port.PayloadLimitsPort;
import com.aether.gateway.core.port.PayloadLimitsStorePort;
import com.aether.gateway.quota.inmemory.InMemoryPayloadLimitsStore;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class PayloadLimitsConfigTest {

    private static final String KEY_ID = "6a2f4c1e-0000-4000-8000-000000000035";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PayloadLimitsConfig.class);

    @Test
    void noConfigurationMeansOnlyTheStandardMessageCeiling() {
        runner.run(context -> assertThat(context.getBean(PayloadLimitsPort.class).limitsFor(KEY_ID)).isEqualTo(PayloadLimits.NONE.cappedAt(1000)));
    }

    @Test
    void defaultsApplyToEveryKeyAndToAnonymousTraffic() {
        runner.withPropertyValues(
                        "aether.payload-limits.default.max-tool-result-bytes=65536",
                        "aether.payload-limits.default.max-messages=60",
                        "aether.payload-limits.default.action=trim",
                        "aether.payload-limits.default.keep-recent-turns=3",
                        "aether.payload-limits.default.max-image-bytes=2000000")
                .run(context -> {
                    PayloadLimits expected = new PayloadLimits(65536, 60, PayloadLimits.OverLimitAction.TRIM, 3, 2_000_000L);
                    PayloadLimitsPort port = context.getBean(PayloadLimitsPort.class);
                    assertThat(port.limitsFor(KEY_ID)).isEqualTo(expected);
                    assertThat(port.limitsFor(null)).isEqualTo(expected);
                });
    }

    @Test
    void limitsAnOperatorStoredForAKeyReplaceTheDefaultsForThatKeyOnly() {
        InMemoryPayloadLimitsStore store = new InMemoryPayloadLimitsStore();
        PayloadLimits stored = new PayloadLimits(200000, null, PayloadLimits.OverLimitAction.TRIM, 2);
        store.save(KEY_ID, stored);
        runner.withBean(PayloadLimitsStorePort.class, () -> store)
                .withPropertyValues("aether.payload-limits.default.max-tool-result-bytes=1000")
                .run(context -> {
                    PayloadLimitsPort port = context.getBean(PayloadLimitsPort.class);
                    assertThat(port.limitsFor(KEY_ID)).isEqualTo(stored.cappedAt(1000));
                    assertThat(port.limitsFor("6a2f4c1e-0000-4000-8000-000000000099").maxToolResultBytes()).isEqualTo(1000);
                    assertThat(port.limitsFor(null).maxToolResultBytes()).isEqualTo(1000);
                });
    }

    @Test
    void aKeyMayRaiseItsMessageLimitUpToTheDefaultHardCeiling() {
        InMemoryPayloadLimitsStore store = new InMemoryPayloadLimitsStore();
        store.save(KEY_ID, new PayloadLimits(null, 5000, PayloadLimits.OverLimitAction.REJECT, 0));
        runner.withBean(PayloadLimitsStorePort.class, () -> store)
                .run(context -> {
                    PayloadLimitsPort port = context.getBean(PayloadLimitsPort.class);
                    assertThat(port.limitsFor(KEY_ID).maxMessages()).isEqualTo(PayloadLimitsConfig.DEFAULT_HARD_MAX_MESSAGES);
                    assertThat(port.limitsFor(null).maxMessages()).isEqualTo(100);
                });
    }

    @Test
    void theHardCeilingIsConfigurable() {
        InMemoryPayloadLimitsStore store = new InMemoryPayloadLimitsStore();
        store.save(KEY_ID, new PayloadLimits(null, 500, PayloadLimits.OverLimitAction.REJECT, 0));
        runner.withBean(PayloadLimitsStorePort.class, () -> store)
                .withPropertyValues("aether.payload-limits.hard-max-messages=300")
                .run(context -> assertThat(context.getBean(PayloadLimitsPort.class).limitsFor(KEY_ID).maxMessages()).isEqualTo(300));
    }

    @Test
    void aNegativeLimitFailsStartup() {
        runner.withPropertyValues("aether.payload-limits.default.max-tool-result-bytes=-1")
                .run(context -> assertThat(context).hasFailed());
    }
}
