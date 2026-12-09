package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.observability.audit.BufferedAuditExporter;
import com.aether.gateway.observability.audit.OtlpLogsAuditExporter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class AuditExportConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(MeterRegistry.class, SimpleMeterRegistry::new)
            .withUserConfiguration(AuditExportConfig.class);

    @Test
    void exportIsOffByDefault() {
        runner.run(context -> assertThat(context.getBean(AuditExportPort.class)).isSameAs(AuditExportPort.NOOP));
    }

    @Test
    void enablingExportStartsTheBufferedS3Exporter() {
        runner.withPropertyValues(
                        "aether.audit.enabled=true",
                        "aether.audit.s3.endpoint=http://localhost:9000",
                        "aether.audit.s3.bucket=audit",
                        "aether.audit.s3.access-key-id=AKID",
                        "aether.audit.s3.secret-access-key=secret")
                .run(context -> assertThat(context.getBean(AuditExportPort.class)).isInstanceOf(BufferedAuditExporter.class));
    }

    @Test
    void enablingExportWithoutABucketFailsStartup() {
        runner.withPropertyValues(
                        "aether.audit.enabled=true",
                        "aether.audit.s3.endpoint=http://localhost:9000",
                        "aether.audit.s3.access-key-id=AKID",
                        "aether.audit.s3.secret-access-key=secret")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theGcsSinkStartsTheBufferedExporter() {
        runner.withPropertyValues(
                        "aether.audit.enabled=true",
                        "aether.audit.sink=gcs",
                        "aether.audit.gcs.endpoint=http://localhost:4443",
                        "aether.audit.gcs.bucket=audit",
                        "aether.audit.gcs.auth=none")
                .run(context -> assertThat(context.getBean(AuditExportPort.class)).isInstanceOf(BufferedAuditExporter.class));
    }

    @Test
    void theAzureBlobSinkStartsTheBufferedExporter() {
        runner.withPropertyValues(
                        "aether.audit.enabled=true",
                        "aether.audit.sink=azure-blob",
                        "aether.audit.azure.account=devstoreaccount1",
                        "aether.audit.azure.container=audit",
                        "aether.audit.azure.account-key=a2V5")
                .run(context -> assertThat(context.getBean(AuditExportPort.class)).isInstanceOf(BufferedAuditExporter.class));
    }

    @Test
    void theOtlpSinkStartsTheOtlpLogsExporter() {
        runner.withPropertyValues(
                        "aether.audit.enabled=true",
                        "aether.audit.sink=otlp",
                        "aether.audit.otlp.endpoint=http://collector:4318/v1/logs")
                .run(context -> assertThat(context.getBean(AuditExportPort.class)).isInstanceOf(OtlpLogsAuditExporter.class));
    }

    @Test
    void anUnknownSinkFailsStartup() {
        runner.withPropertyValues("aether.audit.enabled=true", "aether.audit.sink=ftp")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void theOtlpSinkWithoutAnEndpointFailsStartup() {
        runner.withPropertyValues("aether.audit.enabled=true", "aether.audit.sink=otlp")
                .run(context -> assertThat(context).hasFailed());
    }
}
