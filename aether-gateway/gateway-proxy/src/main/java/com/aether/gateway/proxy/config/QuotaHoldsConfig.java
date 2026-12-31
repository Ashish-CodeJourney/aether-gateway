package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.proxy.web.QuotaHolds;
import com.aether.gateway.quota.internal.SettleFailureLog;
import io.micrometer.core.instrument.binder.MeterBinder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * What every endpoint reserves is in one register, so that it can be
 * renewed while requests run and a shutdown gives it all back in one
 * bounded step.
 */
@Configuration(proxyBeanMethods = false)
@Import(QuotaLease.class)
public class QuotaHoldsConfig {

    private static final Logger log = LoggerFactory.getLogger(QuotaHoldsConfig.class);
    /** The label under which a round of renewals that broke off is counted. */
    private static final String RENEWAL = "renewal";

    /** After the web server has drained and stopped, and long before the connections to the stores close, in phase 0. */
    static final int PHASE = WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE - 1024;

    @Bean
    QuotaHolds quotaHolds(QuotaPort quotaPort, MetricsPort metricsPort) {
        return new QuotaHolds(quotaPort, metricsPort::recordQuotaSettleFailure);
    }

    @Bean
    MeterBinder oldestQuotaHold(QuotaHolds quotaHolds) {
        return registry -> registry.gauge("aether_gateway_quota_oldest_hold_seconds", quotaHolds, holds -> holds.oldestHold().toMillis() / 1_000.0);
    }

    @Bean
    SmartLifecycle quotaHoldsAtShutdown(QuotaHolds quotaHolds, @Value("${aether.quota.shutdown-wait}") Duration shutdownWait,
                                         QuotaLease lease, MetricsPort metricsPort) {
        if (!shutdownWait.isPositive()) {
            throw new IllegalArgumentException("aether.quota.shutdown-wait must be longer than zero, was " + shutdownWait);
        }
        return new SmartLifecycle() {
            private final SettleFailureLog failures = new SettleFailureLog(log::warn);
            private volatile ScheduledExecutorService renewals;

            @Override
            public void start() {
                renewals = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("aether-quota-renewal").factory());
                long period = lease.renewal().toMillis();
                renewals.scheduleAtFixedRate(this::renew, period, period, TimeUnit.MILLISECONDS);
            }

            /** Whatever one round runs into, the next one must come: a schedule ends for good with the first exception it sees. */
            private void renew() {
                try {
                    quotaHolds.renewAll(lease.renewal());
                } catch (Throwable brokeOff) {
                    report(brokeOff);
                }
            }

            private void report(Throwable brokeOff) {
                try {
                    failures.log(RENEWAL, "A round of renewing what running requests hold of their quota broke off: "
                            + SettleFailureLog.causesOf(brokeOff) + ". It is tried again in " + lease.renewal());
                    metricsPort.recordQuotaSettleFailure(RENEWAL);
                } catch (Throwable ignored) {
                    // Nothing is left to report it to, and the next round matters more.
                }
            }

            @Override
            public void stop() {
                renewals.shutdownNow();
                renewals = null;
                quotaHolds.giveBackAll(shutdownWait);
            }

            @Override
            public boolean isRunning() {
                return renewals != null;
            }

            @Override
            public int getPhase() {
                return PHASE;
            }
        };
    }
}
