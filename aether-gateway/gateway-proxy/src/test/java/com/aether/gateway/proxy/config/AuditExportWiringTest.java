package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.observability.audit.S3ObjectStore;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuditExportWiringTest {

    @Test
    void parsesTheCommaSeparatedKeysThatCaptureBodies() {
        UUID key = UUID.fromString("11111111-1111-1111-1111-111111111111");

        BodyCapture capture = AuditExportWiring.bodyCapture(" 11111111-1111-1111-1111-111111111111 , 22222222-2222-2222-2222-222222222222,");

        assertThat(capture.appliesTo(key)).isTrue();
        assertThat(capture.apiKeyIds()).hasSize(2);
    }

    @Test
    void capturesNoBodiesByDefault() {
        assertThat(AuditExportWiring.bodyCapture("")).isEqualTo(BodyCapture.NONE);
        assertThat(AuditExportWiring.bodyCapture(null)).isEqualTo(BodyCapture.NONE);
    }

    @Test
    void namespacesObjectsByInstanceSoReplicasKeepSeparateChains() {
        assertThat(AuditExportWiring.prefix("audit/", "gw-1")).isEqualTo("audit/gw-1");
        assertThat(AuditExportWiring.prefix("", "gw-1")).isEqualTo("gw-1");
    }

    @Test
    void buildsS3SettingsFromTheEnvironment() {
        S3ObjectStore.Settings settings = AuditExportWiring.s3("http://minio:9000", "eu-west-1", "audit", "AKID", "secret", "");

        assertThat(settings.endpoint()).isEqualTo(URI.create("http://minio:9000"));
        assertThat(settings.region()).isEqualTo("eu-west-1");
        assertThat(settings.bucket()).isEqualTo("audit");
        assertThat(settings.credentials().accessKeyId()).isEqualTo("AKID");
        assertThat(settings.credentials().temporary()).isFalse();
    }

    @Test
    void refusesToStartWithoutAnEndpointBucketOrCredentials() {
        assertThatThrownBy(() -> AuditExportWiring.s3("", "eu-west-1", "audit", "AKID", "secret", null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AETHER_AUDIT_S3_ENDPOINT");
        assertThatThrownBy(() -> AuditExportWiring.s3("http://minio:9000", "eu-west-1", " ", "AKID", "secret", null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AETHER_AUDIT_S3_BUCKET");
        assertThatThrownBy(() -> AuditExportWiring.s3("http://minio:9000", "eu-west-1", "audit", "", "secret", null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AETHER_AUDIT_S3_ACCESS_KEY_ID");
        assertThatThrownBy(() -> AuditExportWiring.s3("http://minio:9000", "eu-west-1", "audit", "AKID", null, null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AETHER_AUDIT_S3_SECRET_ACCESS_KEY");
    }

    @Test
    void acceptsOnlyHttpOrHttpsEndpoints() {
        assertThatThrownBy(() -> AuditExportWiring.s3("file:///tmp", "eu-west-1", "audit", "AKID", "secret", null))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("http");
    }
}
