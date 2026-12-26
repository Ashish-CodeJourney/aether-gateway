package com.aether.gateway.core.domain.provider;

import java.util.Map;

/**
 * Issue #170: what routing.yaml says about one provider, as a
 * {@link com.aether.gateway.core.port.ProviderAdapterFactory} reads it.
 * {@code type} selects the factory; the credential settings are names of
 * environment variables or of a stored credential, never a secret.
 */
public interface ProviderDefinition {

    String name();

    String type();

    /** Null for a provider that answers in-process. */
    String baseUrl();

    String apiKeyEnvVar();

    String credentialsRef();

    Cloud cloud();

    Azure azure();

    /** The settings of a {@code bedrock}, {@code bedrock-converse} or {@code vertex} provider; all null for any other type. */
    interface Cloud {

        String region();

        String project();

        String awsAccessKeyIdEnvVar();

        String awsSecretAccessKeyEnvVar();

        String awsSessionTokenEnvVar();

        String serviceAccountEnvVar();

        String publisher();

        boolean usesDefaultChain();

        String batchStorageUri();

        String batchRoleArn();

        String batchBucket();
    }

    /** The settings of an {@code azure-openai} provider. */
    interface Azure {

        String apiVersion();

        Map<String, String> deployments();

        String credentials();

        String tenantIdEnvVar();

        String clientIdEnvVar();

        String clientSecretEnvVar();
    }
}
