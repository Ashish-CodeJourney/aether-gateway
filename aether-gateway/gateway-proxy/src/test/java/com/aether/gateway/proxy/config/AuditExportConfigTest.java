package com.aether.gateway.proxy.config;

import com.aether.gateway.core.port.AuditExportPort;
import com.aether.gateway.observability.audit.BufferedAuditExporter;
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
}
