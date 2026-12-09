package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.observability.audit.AzureBlobObjectStore;
import com.aether.gateway.observability.audit.BufferedAuditExporter;
import com.aether.gateway.observability.audit.GcsObjectStore;
import com.aether.gateway.observability.audit.ObjectStore;
import com.aether.gateway.observability.audit.OtlpLogsAuditExporter;
import com.aether.gateway.observability.audit.S3ObjectStore;
import com.aether.gateway.providers.vertex.AccessTokens;
import com.aether.gateway.providers.vertex.GoogleApplicationDefaultCredentials;
import com.aether.gateway.providers.vertex.TokenEndpointPolicy;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;

@Configuration(proxyBeanMethods = false)
public class AuditExportConfig {

    private static final Set<String> SINKS = Set.of("s3", "gcs", "azure-blob", "otlp");
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    @Bean
    @ConditionalOnProperty(name = "aether.audit.enabled", havingValue = "false", matchIfMissing = true)
    public AuditExportPort disabledAuditExport() {
        return AuditExportPort.NOOP;
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(name = "aether.audit.enabled", havingValue = "true")
    public AuditExportPort auditExporter(
            Environment env,
            @Value("${aether.audit.sink:s3}") String sink,
            @Value("${aether.audit.prefix:audit}") String prefix,
            @Value("${aether.audit.instance-id:}") String instanceId,
            @Value("${aether.audit.max-records-per-file:10000}") int maxRecordsPerFile,
            @Value("${aether.audit.buffer-capacity:10000}") int bufferCapacity,
            @Value("${aether.audit.max-attempts:4}") int maxAttempts,
            @Value("${aether.audit.backoff:PT1S}") String backoff,
            @Value("${aether.audit.capture-bodies-for-keys:}") String captureBodiesForKeys,
            MeterRegistry meterRegistry) {
        String chosen = sink.trim().toLowerCase();
        if (!SINKS.contains(chosen)) {
            throw new IllegalStateException("AETHER_AUDIT_SINK must be one of " + SINKS);
        }
        String instance = instanceId.isBlank() ? hostname() : instanceId;
        if (chosen.equals("otlp")) {
            return new OtlpLogsAuditExporter(new OtlpLogsAuditExporter.Settings(
                    AuditExportWiring.httpEndpoint(env.getProperty("aether.audit.otlp.endpoint", ""), "AETHER_AUDIT_OTLP_ENDPOINT"),
                    AuditExportWiring.headers(env.getProperty("aether.audit.otlp.headers", "")), instance,
                    env.getProperty("aether.audit.otlp.max-batch", Integer.class, 512), bufferCapacity, maxAttempts,
                    Duration.parse(backoff), Duration.ofSeconds(1), AuditExportWiring.bodyCapture(captureBodiesForKeys), TIMEOUT),
                    Thread::sleep, meterRegistry);
        }
        BufferedAuditExporter.Settings settings = new BufferedAuditExporter.Settings(
                AuditExportWiring.prefix(prefix, instance, Clock.systemUTC().instant()),
                maxRecordsPerFile, bufferCapacity, maxAttempts, Duration.parse(backoff), Duration.ofSeconds(1),
                AuditExportWiring.bodyCapture(captureBodiesForKeys));
        return new BufferedAuditExporter(objectStore(chosen, env), settings, Clock.systemUTC(), Thread::sleep, meterRegistry);
    }

    private static ObjectStore objectStore(String sink, Environment env) {
        return switch (sink) {
            case "gcs" -> new GcsObjectStore(
                    AuditExportWiring.gcs(env.getProperty("aether.audit.gcs.endpoint", ""), env.getProperty("aether.audit.gcs.bucket", "")),
                    googleTokens(env.getProperty("aether.audit.gcs.auth", "adc"))::accessToken, TIMEOUT);
            case "azure-blob" -> new AzureBlobObjectStore(AuditExportWiring.azure(
                    env.getProperty("aether.audit.azure.endpoint", ""), env.getProperty("aether.audit.azure.account", ""),
                    env.getProperty("aether.audit.azure.container", ""), env.getProperty("aether.audit.azure.account-key", "")),
                    TIMEOUT, Clock.systemUTC());
            default -> new S3ObjectStore(AuditExportWiring.s3(
                    env.getProperty("aether.audit.s3.endpoint", ""), env.getProperty("aether.audit.s3.region", "us-east-1"),
                    env.getProperty("aether.audit.s3.bucket", ""), env.getProperty("aether.audit.s3.access-key-id", ""),
                    env.getProperty("aether.audit.s3.secret-access-key", ""), env.getProperty("aether.audit.s3.session-token", "")),
                    TIMEOUT, Clock.systemUTC());
        };
    }

    private static AccessTokens googleTokens(String auth) {
        return switch (auth.trim().toLowerCase()) {
            case "none" -> () -> null;
            case "adc" -> GoogleApplicationDefaultCredentials.standard(System.getenv(), Path.of(System.getProperty("user.home")),
                    TokenEndpointPolicy.fromSetting(System.getenv(TokenEndpointPolicy.SETTING)), Clock.systemUTC());
            default -> throw new IllegalStateException("AETHER_AUDIT_GCS_AUTH must be adc or none");
        };
    }

    private static String hostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "gateway";
        }
    }
}
