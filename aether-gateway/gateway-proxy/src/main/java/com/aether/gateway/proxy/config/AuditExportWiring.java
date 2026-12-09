package com.aether.gateway.proxy.config;

import com.aether.gateway.core.domain.audit.BodyCapture;
import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.observability.audit.AzureBlobObjectStore;
import com.aether.gateway.observability.audit.GcsObjectStore;
import com.aether.gateway.observability.audit.S3ObjectStore;

import java.net.URI;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Map;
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
        URI uri = httpEndpoint(endpoint, "AETHER_AUDIT_S3_ENDPOINT");
        return new S3ObjectStore.Settings(uri, required(region, "AETHER_AUDIT_S3_REGION"),
                required(bucket, "AETHER_AUDIT_S3_BUCKET"),
                new AwsCredentials(required(accessKeyId, "AETHER_AUDIT_S3_ACCESS_KEY_ID"),
                        required(secretAccessKey, "AETHER_AUDIT_S3_SECRET_ACCESS_KEY"), blank(sessionToken) ? null : sessionToken));
    }

    static GcsObjectStore.Settings gcs(String endpoint, String bucket) {
        return new GcsObjectStore.Settings(httpEndpoint(blank(endpoint) ? "https://storage.googleapis.com" : endpoint,
                "AETHER_AUDIT_GCS_ENDPOINT"), required(bucket, "AETHER_AUDIT_GCS_BUCKET"));
    }

    static AzureBlobObjectStore.Settings azure(String endpoint, String account, String container, String accountKey) {
        String name = required(account, "AETHER_AUDIT_AZURE_ACCOUNT");
        URI uri = httpEndpoint(blank(endpoint) ? "https://" + name + ".blob.core.windows.net" : endpoint, "AETHER_AUDIT_AZURE_ENDPOINT");
        return new AzureBlobObjectStore.Settings(uri, name, required(container, "AETHER_AUDIT_AZURE_CONTAINER"),
                required(accountKey, "AETHER_AUDIT_AZURE_ACCOUNT_KEY"));
    }

    static Map<String, String> headers(String csv) {
        if (blank(csv)) {
            return Map.of();
        }
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(pair -> !pair.isEmpty())
                .map(pair -> {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) {
                        throw new IllegalStateException("AETHER_AUDIT_OTLP_HEADERS entries must look like name=value");
                    }
                    return Map.entry(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                })
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    static URI httpEndpoint(String endpoint, String name) {
        URI uri = URI.create(required(endpoint, name));
        if (uri.getScheme() == null || !ALLOWED_SCHEMES.contains(uri.getScheme().toLowerCase())) {
            throw new IllegalStateException(name + " must use http or https");
        }
        return uri;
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
