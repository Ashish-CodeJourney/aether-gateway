package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.observability.audit.S3ObjectStore;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Instant;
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
    void namespacesObjectsByInstanceAndProcessStartSoNoChainOverwritesAnother() {
        Instant started = Instant.parse("2026-12-08T10:15:30Z");

        assertThat(AuditExportWiring.prefix("audit/", "gw-1", started)).isEqualTo("audit/gw-1/20261208T101530Z");
        assertThat(AuditExportWiring.prefix("", "gw-1", started)).isEqualTo("gw-1/20261208T101530Z");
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

    @Test
    void parsesOtlpHeadersFromACommaSeparatedList() {
        assertThat(AuditExportWiring.headers("authorization=Bearer abc, x-tenant = t1,"))
                .containsExactlyInAnyOrderEntriesOf(java.util.Map.of("authorization", "Bearer abc", "x-tenant", "t1"));
        assertThat(AuditExportWiring.headers("")).isEmpty();
    }

    @Test
    void refusesAMalformedOtlpHeaderWithoutEchoingItsValue() {
        assertThatThrownBy(() -> AuditExportWiring.headers("Bearer-secret-token"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AETHER_AUDIT_OTLP_HEADERS")
                .hasMessageNotContaining("secret");
    }

    @Test
    void defaultsTheAzureEndpointToTheAccountsBlobHost() {
        assertThat(AuditExportWiring.azure("", "acct", "audit", "a2V5").endpoint())
                .isEqualTo(URI.create("https://acct.blob.core.windows.net"));
        assertThatThrownBy(() -> AuditExportWiring.azure("", "acct", "audit", ""))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AETHER_AUDIT_AZURE_ACCOUNT_KEY");
    }

    @Test
    void refusesANonHttpOtlpEndpoint() {
        assertThatThrownBy(() -> AuditExportWiring.httpEndpoint("file:///tmp/x", "AETHER_AUDIT_OTLP_ENDPOINT"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("AETHER_AUDIT_OTLP_ENDPOINT");
    }
}
