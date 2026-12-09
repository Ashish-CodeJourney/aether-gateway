package com.aether.gateway.router.routing;

public record CloudSettings(
        String region,
        String project,
        String awsAccessKeyIdEnvVar,
        String awsSecretAccessKeyEnvVar,
        String awsSessionTokenEnvVar,
        String serviceAccountEnvVar,
        String publisher,
        String credentials,
        String batchStorageUri,
        String batchRoleArn) {

    public static final String STATIC = "static";
    public static final String DEFAULT_CHAIN = "default";

    public static final CloudSettings NONE = new CloudSettings(null, null, null, null, null, null, null);

    /**
     * {@code batchStorageUri} and {@code batchRoleArn} (issue #26) are where
     * a Bedrock provider's batch inference keeps its files and the IAM role
     * that runs its jobs; without both it offers no batch API.
     */
    public CloudSettings(String region, String project, String awsAccessKeyIdEnvVar, String awsSecretAccessKeyEnvVar,
                         String awsSessionTokenEnvVar, String serviceAccountEnvVar, String publisher, String credentials) {
        this(region, project, awsAccessKeyIdEnvVar, awsSecretAccessKeyEnvVar, awsSessionTokenEnvVar, serviceAccountEnvVar,
                publisher, credentials, null, null);
    }

    public CloudSettings(String region, String project, String awsAccessKeyIdEnvVar, String awsSecretAccessKeyEnvVar,
                         String awsSessionTokenEnvVar, String serviceAccountEnvVar, String publisher) {
        this(region, project, awsAccessKeyIdEnvVar, awsSecretAccessKeyEnvVar, awsSessionTokenEnvVar, serviceAccountEnvVar,
                publisher, STATIC);
    }

    public boolean usesDefaultChain() {
        return DEFAULT_CHAIN.equals(credentials);
    }
}
