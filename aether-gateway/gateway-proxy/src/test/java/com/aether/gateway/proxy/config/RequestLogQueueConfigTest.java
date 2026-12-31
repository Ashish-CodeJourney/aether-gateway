package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.ApiKeyContext;
import com.aether.gateway.core.domain.QuotaDecision;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.observability.QueuedRequestLog;
import com.aether.gateway.observability.RequestLogBatchStore;
import com.aether.gateway.observability.RequestLogQueueSettings;
import com.aether.gateway.proxy.web.QuotaHolds;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.convert.ApplicationConversionService;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.support.DefaultLifecycleProcessor;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RequestLogQueueConfigTest {

    private static ApplicationContextRunner gateway() {
        return new ApplicationContextRunner()
                .withInitializer(context -> context.getBeanFactory().setConversionService(ApplicationConversionService.getSharedInstance()))
                .withUserConfiguration(RequestLogQueueConfig.class)
                .withPropertyValues(
                        "aether.request-log.queue-capacity=1000",
                        "aether.request-log.batch-size=100",
                        "aether.request-log.flush-interval=1m",
                        "aether.request-log.shutdown-wait=20s");
    }

    @Test
    void theSettingsAreTheOnesConfigured() {
        gateway().run(context -> assertThat(context.getBean(RequestLogQueueSettings.class))
                .isEqualTo(new RequestLogQueueSettings(1000, 100, Duration.ofMinutes(1), Duration.ofSeconds(20))));
    }

    @ParameterizedTest
    @CsvSource({"queue-capacity, 0", "queue-capacity, 99999999999", "queue-capacity, many", "batch-size, 99999999999", "batch-size, 0", "batch-size, 2001", "flush-interval, -1s", "flush-interval, 2m",
            "shutdown-wait, 0s", "shutdown-wait, -5s"})
    void aSettingThatCannotWorkIsRefusedAtStartup(String setting, String value) {
        gateway().withPropertyValues("aether.request-log." + setting + "=" + value)
                .run(context -> assertThat(context).getFailure().rootCause().hasMessageStartingWith("aether.request-log." + setting + " must be "));
    }

    @ParameterizedTest
    @ValueSource(strings = {"1ms", "200000000d"})
    void anyLongerShutdownWaitIsAccepted(String wait) {
        gateway().withPropertyValues("aether.request-log.shutdown-wait=" + wait).run(context -> assertThat(context).hasNotFailed());
    }

    /** Milliseconds, as Spring reads a bare number, would be a wait that writes nothing. */
    @Test
    void aShutdownWaitWithoutAUnitIsInSeconds() {
        gateway().withPropertyValues("aether.request-log.shutdown-wait=7")
                .run(context -> assertThat(context.getBean(RequestLogQueueSettings.class).shutdownWait()).isEqualTo(Duration.ofSeconds(7)));
    }

    @Test
    void aLogWithoutAQueueNeedsNothingAtShutdown() {
        gateway().run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(QueuedRequestLog.class));
    }

    /** The request cut by the shutdown gives back its quota and logs its row, and only then do the connections to the stores close. */
    @Test
    void theLogIsWrittenAfterTheQuotaStepAndBeforeTheStoresClose() {
        List<String> events = new CopyOnWriteArrayList<>();
        QuotaPort quota = mock(QuotaPort.class);
        when(quota.checkAndReserve(any(), anyString(), anyLong()))
                .thenAnswer(call -> new QuotaDecision.Allowed(call.getArgument(1), 1, false));
        RequestLogBatchStore store = new RequestLogBatchStore() {
            @Override
            public void write(List<RequestLogEntry> rows) {
                rows.forEach(row -> events.add("row " + row.status()));
            }

            @Override
            public boolean isUnavailable(Throwable failure) {
                return false;
            }
        };

        gateway().withUserConfiguration(QuotaHoldsConfig.class)
                .withPropertyValues("aether.quota.shutdown-wait=200ms")
                .withBean(QuotaPort.class, () -> quota)
                .withBean(MetricsPort.class, () -> mock(MetricsPort.class))
                .withBean(QueuedRequestLog.class, () -> new QueuedRequestLog(store,
                        new RequestLogQueueSettings(1000, 100, Duration.ofMinutes(1), Duration.ofSeconds(20)), new SimpleMeterRegistry()))
                .withBean("webServer", SmartLifecycle.class, () -> step(WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE, "web server stopped", events))
                .withBean("stores", SmartLifecycle.class, () -> step(0, "stores closed", events))
                .run(context -> {
                    QueuedRequestLog log = context.getBean(QueuedRequestLog.class);
                    doAnswer(call -> {
                        events.add("quota given back");
                        log.log(row("CANCELLED"));
                        return null;
                    }).when(quota).reconcile(anyString(), anyString(), anyLong());
                    context.getBean(QuotaHolds.class).open().reserve(
                            new ApiKeyContext("k", null, null, null, null, List.of()), "r", 1, QuotaHolds.CustomerCharge.NONE);
                    log.log(row("OK"));

                    context.getBean(DefaultLifecycleProcessor.class).stop();

                    assertThat(events).containsExactly("web server stopped", "quota given back", "row OK", "row CANCELLED", "stores closed");
                });
    }

    /** A drain that ran out of time takes no more rows, until the gateway is started again. */
    @Test
    void aGatewayThatIsStartedAgainLogsAgain() {
        AtomicBoolean down = new AtomicBoolean(true);
        List<String> written = new CopyOnWriteArrayList<>();
        RequestLogBatchStore store = new RequestLogBatchStore() {
            @Override
            public void write(List<RequestLogEntry> rows) {
                if (down.get()) {
                    throw new IllegalStateException("down");
                }
                rows.forEach(row -> written.add(row.status()));
            }

            @Override
            public boolean isUnavailable(Throwable failure) {
                return true;
            }
        };
        gateway().withBean(QueuedRequestLog.class, () -> new QueuedRequestLog(store,
                        new RequestLogQueueSettings(1000, 100, Duration.ZERO, Duration.ofMillis(100)), new SimpleMeterRegistry()))
                .run(context -> {
                    QueuedRequestLog log = context.getBean(QueuedRequestLog.class);
                    log.log(row("BEFORE"));
                    context.getBean(DefaultLifecycleProcessor.class).stop();
                    down.set(false);

                    context.getBean(DefaultLifecycleProcessor.class).start();
                    log.log(row("AFTER"));
                    log.close();

                    assertThat(written).containsExactly("AFTER");
                });
    }

    private static SmartLifecycle step(int phase, String event, List<String> events) {
        return new ShutdownStep(phase, () -> events.add(event));
    }

    private static RequestLogEntry row(String status) {
        return new RequestLogEntry(
                UUID.randomUUID(), UUID.randomUUID(), null, "r", "p", "m", null, null, false, "MISS", null,
                1, 1, BigDecimal.ONE, BigDecimal.ZERO, 1, 1, 1, List.of(), status, null, Instant.now());
    }
}
