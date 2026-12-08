package com.aether.gateway.router.routing;

public record CloudSettings(
        String region,
        String project,
        String awsAccessKeyIdEnvVar,
        String awsSecretAccessKeyEnvVar,
        String awsSessionTokenEnvVar,
        String serviceAccountEnvVar,
        String publisher,
        String credentials) {

    public static final String STATIC = "static";
    public static final String DEFAULT_CHAIN = "default";

    public static final CloudSettings NONE = new CloudSettings(null, null, null, null, null, null, null);

    public CloudSettings(String region, String project, String awsAccessKeyIdEnvVar, String awsSecretAccessKeyEnvVar,
                         String awsSessionTokenEnvVar, String serviceAccountEnvVar, String publisher) {
        this(region, project, awsAccessKeyIdEnvVar, awsSecretAccessKeyEnvVar, awsSessionTokenEnvVar, serviceAccountEnvVar,
                publisher, STATIC);
    }

    public boolean usesDefaultChain() {
        return DEFAULT_CHAIN.equals(credentials);
    }
}
