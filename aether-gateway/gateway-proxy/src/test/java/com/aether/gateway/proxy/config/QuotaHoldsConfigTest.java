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

    private static ApplicationContextRunner leasing(String lease) {
        return waiting("3s").withPropertyValues("aether.quota.lease=" + lease);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0s", "-5m", "9999ms", "3601s", "7d"})
    void aLeaseThatIsTooShortToRenewOrTooLongToRecoverIsRefusedAtStartup(String lease) {
        leasing(lease).run(context -> assertThat(context).getFailure()
                .rootCause().hasMessageStartingWith("aether.quota.lease must be from 10s to 1h, was "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"10s", "5m", "1h"})
    void aLeaseWithinTheRangeIsAccepted(String lease) {
        leasing(lease).run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void theLeaseIsFiveMinutesUnlessSet() {
        waiting("3s").run(context -> assertThat(context.getBean(QuotaLease.class).duration()).isEqualTo(java.time.Duration.ofMinutes(5)));
    }

    @Test
    void whatARunningRequestHoldsIsRenewedWhileTheGatewayRuns() {
        leasing("10s").run(context -> {
            QuotaPort quota = context.getBean(QuotaPort.class);
            var key = new com.aether.gateway.core.domain.ApiKeyContext("k", null, 1, null);
            org.mockito.Mockito.when(quota.checkAndReserve(key, "stream", 1))
                    .thenReturn(new com.aether.gateway.core.domain.QuotaDecision.Allowed("stream", 1, false));
            context.getBean(com.aether.gateway.proxy.web.QuotaHolds.class).open()
                    .reserve(key, "stream", 1, com.aether.gateway.proxy.web.QuotaHolds.CustomerCharge.NONE);

            org.mockito.Mockito.verify(quota, org.mockito.Mockito.timeout(8_000).atLeast(2)).renewConcurrencySlots("k", java.util.List.of("stream"));
        });
    }

    @Test
    void theAgeOfTheOldestHoldIsAGauge() {
        waiting("3s").run(context -> {
            QuotaPort quota = context.getBean(QuotaPort.class);
            var key = new com.aether.gateway.core.domain.ApiKeyContext("k", null, 1, null);
            org.mockito.Mockito.when(quota.checkAndReserve(key, "forgotten", 1))
                    .thenReturn(new com.aether.gateway.core.domain.QuotaDecision.Allowed("forgotten", 1, false));
            var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
            context.getBean(io.micrometer.core.instrument.binder.MeterBinder.class).bindTo(registry);
            var gauge = registry.get("aether_gateway_quota_oldest_hold_seconds").gauge();
            assertThat(gauge.value()).isZero();

            context.getBean(com.aether.gateway.proxy.web.QuotaHolds.class).open()
                    .reserve(key, "forgotten", 1, com.aether.gateway.proxy.web.QuotaHolds.CustomerCharge.NONE);
            Thread.sleep(50);

            assertThat(gauge.value()).isBetween(0.05, 30.0);
        });
    }

    /** Else the slots of long requests would run out for as long as the gateway lives, and nobody would hear of it. */
    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void aRoundOfRenewalsThatBreaksOffIsCountedAndFollowedByTheNext(org.springframework.boot.test.system.CapturedOutput output) {
        var holds = mock(com.aether.gateway.proxy.web.QuotaHolds.class);
        var metrics = mock(MetricsPort.class);
        org.mockito.Mockito.doThrow(new OutOfMemoryError("unable to create native thread")).doNothing().when(holds)
                .renewAll(org.mockito.ArgumentMatchers.any());
        org.mockito.Mockito.doThrow(new IllegalStateException("no metrics either")).when(metrics).recordQuotaSettleFailure("renewal");

        var lifecycle = new QuotaHoldsConfig().quotaHoldsAtShutdown(holds, java.time.Duration.ofSeconds(1), new QuotaLease("10s"), metrics);
        lifecycle.start();
        try {
            org.mockito.Mockito.verify(holds, org.mockito.Mockito.timeout(15_000).atLeast(2)).renewAll(java.time.Duration.ofMillis(2_500));
        } finally {
            lifecycle.stop();
        }

        org.mockito.Mockito.verify(metrics).recordQuotaSettleFailure("renewal");
        assertThat(output).contains("OutOfMemoryError: unable to create native thread");
    }
}
