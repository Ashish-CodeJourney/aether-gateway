package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.provider.ProviderDefinition;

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
        String batchRoleArn,
        String batchBucket) implements ProviderDefinition.Cloud {

    public static final String STATIC = "static";
    public static final String DEFAULT_CHAIN = "default";

    public static final CloudSettings NONE = new CloudSettings(null, null, null, null, null, null, null);

    /**
     * {@code batchStorageUri} and {@code batchRoleArn} (issue #26) are where
     * a Bedrock provider's batch inference keeps its files and the IAM role
     * that runs its jobs; without both it offers no batch API.
     * {@code batchBucket} is the Cloud Storage bucket a Vertex provider's
     * batch prediction jobs read and write; without it Vertex offers none.
     */
    public CloudSettings(String region, String project, String awsAccessKeyIdEnvVar, String awsSecretAccessKeyEnvVar,
                         String awsSessionTokenEnvVar, String serviceAccountEnvVar, String publisher, String credentials,
                         String batchStorageUri, String batchRoleArn) {
        this(region, project, awsAccessKeyIdEnvVar, awsSecretAccessKeyEnvVar, awsSessionTokenEnvVar, serviceAccountEnvVar,
                publisher, credentials, batchStorageUri, batchRoleArn, null);
    }

    public CloudSettings(String region, String project, String awsAccessKeyIdEnvVar, String awsSecretAccessKeyEnvVar,
                         String awsSessionTokenEnvVar, String serviceAccountEnvVar, String publisher, String credentials,
                         String batchBucket) {
        this(region, project, awsAccessKeyIdEnvVar, awsSecretAccessKeyEnvVar, awsSessionTokenEnvVar, serviceAccountEnvVar,
                publisher, credentials, null, null, batchBucket);
    }

    public CloudSettings(String region, String project, String awsAccessKeyIdEnvVar, String awsSecretAccessKeyEnvVar,
                         String awsSessionTokenEnvVar, String serviceAccountEnvVar, String publisher, String credentials) {
        this(region, project, awsAccessKeyIdEnvVar, awsSecretAccessKeyEnvVar, awsSessionTokenEnvVar, serviceAccountEnvVar,
                publisher, credentials, null, null, null);
    }

    public CloudSettings(String region, String project, String awsAccessKeyIdEnvVar, String awsSecretAccessKeyEnvVar,
                         String awsSessionTokenEnvVar, String serviceAccountEnvVar, String publisher) {
        this(region, project, awsAccessKeyIdEnvVar, awsSecretAccessKeyEnvVar, awsSessionTokenEnvVar, serviceAccountEnvVar,
                publisher, STATIC);
    }

    @Override
    public boolean usesDefaultChain() {
        return DEFAULT_CHAIN.equals(credentials);
    }
}
