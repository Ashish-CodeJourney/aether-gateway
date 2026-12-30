package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class QuotaHoldsConfigTest {

    private static ApplicationContextRunner waiting(String shutdownWait) {
        return new ApplicationContextRunner()
                .withInitializer(context -> context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
                .withBean(QuotaPort.class, () -> mock(QuotaPort.class))
                .withBean(MetricsPort.class, () -> mock(MetricsPort.class))
                .withUserConfiguration(QuotaHoldsConfig.class)
                .withPropertyValues("aether.quota.shutdown-wait=" + shutdownWait);
    }

    /** It would leave every slot and customer hold behind at each shutdown. */
    @ParameterizedTest
    @ValueSource(strings = {"0s", "-5s"})
    void aShutdownThatWouldWaitForNothingIsRefusedAtStartup(String shutdownWait) {
        waiting(shutdownWait).run(context -> assertThat(context).getFailure().hasStackTraceContaining("aether.quota.shutdown-wait"));
    }

    @Test
    void theRefusalSaysWhatIsAllowedAndWhatWasSet() {
        waiting("-5s").run(context -> assertThat(context).getFailure()
                .hasRootCauseMessage("aether.quota.shutdown-wait must be longer than zero, was PT-5S"));
    }

    @Test
    void aWaitThatIsNoDurationIsRefusedAtStartup() {
        waiting("abc").run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {"1ms", "3s", "200000000d"})
    void anyLongerWaitIsAccepted(String shutdownWait) {
        waiting(shutdownWait).run(context -> assertThat(context).hasNotFailed());
    }
}
