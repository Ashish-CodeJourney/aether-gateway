package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.MetricsPort;
import com.aether.gateway.core.port.QuotaPort;
import com.aether.gateway.proxy.web.ExchangeEnd;
import com.aether.gateway.proxy.web.QuotaHolds;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/** What every endpoint reserves is in one register, so that a shutdown gives it all back in one bounded step. */
@Configuration(proxyBeanMethods = false)
public class QuotaHoldsConfig {

    /** After the web server has drained and stopped, and long before the connections to the stores close, in phase 0. */
    static final int PHASE = WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE - 1024;

    @Bean
    QuotaHolds quotaHolds(QuotaPort quotaPort, MetricsPort metricsPort) {
        return new QuotaHolds(quotaPort, metricsPort::recordQuotaSettleFailure);
    }

    @Bean
    SmartLifecycle quotaHoldsAtShutdown(
            QuotaHolds quotaHolds, ObjectProvider<ExchangeEnd.Filter> exchanges, @Value("${aether.quota.shutdown-wait}") Duration shutdownWait) {
        if (!shutdownWait.isPositive()) {
            throw new IllegalArgumentException("aether.quota.shutdown-wait must be longer than zero, was " + shutdownWait);
        }
        return new ShutdownStep(PHASE, () -> {
            exchanges.ifAvailable(ExchangeEnd.Filter::endAll);
            quotaHolds.giveBackAll(shutdownWait);
        });
    }
}
