package com.aether.gateway.providers.bedrock;

/**
 * Issue #26: where Bedrock batch inference keeps its files and which IAM
 * service role runs the jobs. {@code storageUri} is an {@code s3://bucket/prefix}
 * the gateway writes input to and Bedrock writes output under.
 * {@code controlPlaneUrl} and {@code s3Url} default to the region's
 * public endpoints when null.
 */
public record BedrockBatchSettings(String storageUri, String roleArn, String controlPlaneUrl, String s3Url) {

    public BedrockBatchSettings(String storageUri, String roleArn) {
        this(storageUri, roleArn, null, null);
    }

    public boolean configured() {
        return storageUri != null && storageUri.startsWith("s3://") && storageUri.length() > "s3://".length()
                && roleArn != null && !roleArn.isBlank();
    }

    String controlPlaneUrl(String region) {
        return trimmed(controlPlaneUrl == null ? "https://bedrock." + region + ".amazonaws.com" : controlPlaneUrl);
    }

    String s3Url(String region) {
        return trimmed(s3Url == null ? "https://s3." + region + ".amazonaws.com" : s3Url);
    }

    private static String trimmed(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
