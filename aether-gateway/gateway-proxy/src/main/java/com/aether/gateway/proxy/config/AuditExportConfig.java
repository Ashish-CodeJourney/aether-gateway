package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.observability.audit.BufferedAuditExporter;
import com.aether.gateway.observability.audit.S3ObjectStore;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Duration;

@Configuration(proxyBeanMethods = false)
public class AuditExportConfig {

    @Bean
    @ConditionalOnProperty(name = "aether.audit.enabled", havingValue = "false", matchIfMissing = true)
    public AuditExportPort disabledAuditExport() {
        return AuditExportPort.NOOP;
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "aether.audit.enabled", havingValue = "true")
    public BufferedAuditExporter s3AuditExporter(
            @Value("${aether.audit.s3.endpoint:}") String endpoint,
            @Value("${aether.audit.s3.region:us-east-1}") String region,
            @Value("${aether.audit.s3.bucket:}") String bucket,
            @Value("${aether.audit.s3.access-key-id:}") String accessKeyId,
            @Value("${aether.audit.s3.secret-access-key:}") String secretAccessKey,
            @Value("${aether.audit.s3.session-token:}") String sessionToken,
            @Value("${aether.audit.prefix:audit}") String prefix,
            @Value("${aether.audit.instance-id:}") String instanceId,
            @Value("${aether.audit.max-records-per-file:10000}") int maxRecordsPerFile,
            @Value("${aether.audit.buffer-capacity:10000}") int bufferCapacity,
            @Value("${aether.audit.max-attempts:4}") int maxAttempts,
            @Value("${aether.audit.backoff:PT1S}") String backoff,
            @Value("${aether.audit.capture-bodies-for-keys:}") String captureBodiesForKeys,
            MeterRegistry meterRegistry) {
        S3ObjectStore store = new S3ObjectStore(
                AuditExportWiring.s3(endpoint, region, bucket, accessKeyId, secretAccessKey, sessionToken),
                Duration.ofSeconds(30), Clock.systemUTC());
        BufferedAuditExporter.Settings settings = new BufferedAuditExporter.Settings(
                AuditExportWiring.prefix(prefix, instanceId.isBlank() ? hostname() : instanceId, Clock.systemUTC().instant()),
                maxRecordsPerFile, bufferCapacity, maxAttempts, Duration.parse(backoff), Duration.ofSeconds(1),
                AuditExportWiring.bodyCapture(captureBodiesForKeys));
        return new BufferedAuditExporter(store, settings, Clock.systemUTC(), Thread::sleep, meterRegistry);
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "gateway";
        }
    }
}
