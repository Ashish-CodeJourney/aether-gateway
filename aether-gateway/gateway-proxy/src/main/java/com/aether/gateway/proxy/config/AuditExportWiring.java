package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.observability.audit.S3ObjectStore;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

final class AuditExportWiring {

    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");
    private static final DateTimeFormatter RUN_ID = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private AuditExportWiring() {
    }

    static BodyCapture bodyCapture(String csv) {
        if (blank(csv)) {
            return BodyCapture.NONE;
        }
        return new BodyCapture(Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(id -> !id.isEmpty())
                .collect(Collectors.toUnmodifiableSet()));
    }

    static String prefix(String prefix, String instanceId, Instant processStart) {
        String trimmed = prefix == null ? "" : prefix.replaceAll("/+$", "");
        String run = instanceId + "/" + RUN_ID.format(processStart);
        return trimmed.isEmpty() ? run : trimmed + "/" + run;
    }

    static S3ObjectStore.Settings s3(
            String endpoint, String region, String bucket, String accessKeyId, String secretAccessKey, String sessionToken) {
        URI uri = URI.create(required(endpoint, "AETHER_AUDIT_S3_ENDPOINT"));
        if (uri.getScheme() == null || !ALLOWED_SCHEMES.contains(uri.getScheme().toLowerCase())) {
            throw new IllegalStateException("AETHER_AUDIT_S3_ENDPOINT must use http or https");
        }
        return new S3ObjectStore.Settings(uri, required(region, "AETHER_AUDIT_S3_REGION"),
                required(bucket, "AETHER_AUDIT_S3_BUCKET"),
                new AwsCredentials(required(accessKeyId, "AETHER_AUDIT_S3_ACCESS_KEY_ID"),
                        required(secretAccessKey, "AETHER_AUDIT_S3_SECRET_ACCESS_KEY"), blank(sessionToken) ? null : sessionToken));
    }

    private static String required(String value, String name) {
        if (blank(value)) {
            throw new IllegalStateException(name + " is required when audit export is enabled");
        }
        return value.trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
