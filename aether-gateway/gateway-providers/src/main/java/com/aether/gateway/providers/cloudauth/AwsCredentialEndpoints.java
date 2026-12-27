package com.aether.gateway.providers.cloudauth;

import java.util.Map;

/**
 * Where AWS credentials are fetched from. The container and instance
 * metadata addresses are link-local and are reachable only through this
 * type, never as a provider base URL (the SSRF check on base URLs still
 * rejects those).
 */
public record AwsCredentialEndpoints(String sts, String containerBase, String instanceMetadataBase) {

    public static final String ECS_CONTAINER_BASE = "http://169.254.170.2";
    public static final String EC2_INSTANCE_METADATA_BASE = "http://169.254.169.254";

    public static AwsCredentialEndpoints aws() {
        return new AwsCredentialEndpoints(null, ECS_CONTAINER_BASE, EC2_INSTANCE_METADATA_BASE);
    }

    String stsFor(Map<String, String> env) {
        if (sts != null) {
            return sts;
        }
        String region = env.getOrDefault("AWS_REGION", env.get("AWS_DEFAULT_REGION"));
        return region == null || region.isBlank()
                ? "https://sts.amazonaws.com"
                : "https://sts." + region + ".amazonaws.com";
    }
}
