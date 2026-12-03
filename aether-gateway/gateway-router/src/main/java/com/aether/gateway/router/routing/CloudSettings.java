package com.aether.gateway.router.routing;

public record CloudSettings(
        String region,
        String project,
        String awsAccessKeyIdEnvVar,
        String awsSecretAccessKeyEnvVar,
        String awsSessionTokenEnvVar,
        String serviceAccountEnvVar,
        String publisher) {

    public static final CloudSettings NONE = new CloudSettings(null, null, null, null, null, null, null);
}
