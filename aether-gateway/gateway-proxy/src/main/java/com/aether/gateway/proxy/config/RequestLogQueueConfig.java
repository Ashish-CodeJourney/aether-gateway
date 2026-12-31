package com.aether.gateway.proxy.config;

import com.aether.gateway.observability.QueuedRequestLog;
import com.aether.gateway.observability.RequestLogQueueSettings;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationUnit;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.time.temporal.ChronoUnit;

/** The queue in front of the request log's store, in the modes that have one, and its last writes when the gateway stops. */
@Configuration(proxyBeanMethods = false)
public class RequestLogQueueConfig {

    /** After the step in which cut requests end and log their rows, and before the connections to the stores close, in phase 0. */
    static final int PHASE = QuotaHoldsConfig.PHASE - 1024;

    @Bean
    RequestLogQueueSettings requestLogQueueSettings(
            @Value("${aether.request-log.queue-capacity}") String capacity,
            @Value("${aether.request-log.batch-size}") String batchSize,
            @Value("${aether.request-log.flush-interval}") Duration flushInterval,
            @Value("${aether.request-log.shutdown-wait}") @DurationUnit(ChronoUnit.SECONDS) Duration shutdownWait) {
        return new RequestLogQueueSettings(
                number("queue-capacity", capacity), number("batch-size", batchSize), flushInterval, shutdownWait);
    }

    private static int number(String setting, String value) {
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(
                    "aether.request-log." + setting + " must be a whole number of at most " + Integer.MAX_VALUE + ", was " + value);
        }
    }

    @Bean
    SmartLifecycle requestLogAtShutdown(ObjectProvider<QueuedRequestLog> requestLog) {
        return new ShutdownStep(PHASE,
                () -> requestLog.ifAvailable(QueuedRequestLog::reopen),
                () -> requestLog.ifAvailable(QueuedRequestLog::drain));
    }
}
