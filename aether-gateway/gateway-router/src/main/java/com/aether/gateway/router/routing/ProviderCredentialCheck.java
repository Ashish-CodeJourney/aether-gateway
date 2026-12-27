package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.provider.ProviderAdapterContext;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Issue #198: decides whether a provider in routing.yaml has the
 * credentials its type and credential mode call for. It reads the same
 * variables the adapters do and reports only their names and the
 * routing.yaml settings that name them.
 *
 * <p>A provider is reported when a variable it names, itself or by its
 * type's default, is unset or blank, or when the stored credential it
 * references does not resolve. A provider that names nothing (an
 * {@code openai-compatible} server with no key) and one whose
 * credentials come from an ambient source this check cannot ask without
 * a network call (an AWS or Google default chain, an Azure managed
 * identity) are not.
 */
final class ProviderCredentialCheck {

    private static final Set<String> TYPES_THAT_SEND_NO_CREDENTIALS = Set.of("mock", "echo");
    private static final Set<String> BEDROCK_TYPES = Set.of("bedrock", "bedrock-converse");

    private final ProviderAdapterContext context;
    private final Function<String, Optional<String>> storedCredentials;

    ProviderCredentialCheck(ProviderAdapterContext context, Function<String, Optional<String>> storedCredentials) {
        this.context = context;
        this.storedCredentials = storedCredentials;
    }

    Optional<String> missing(ProviderConfig provider) {
        if (provider.credentialsRef() != null) {
            return missingStoredCredential(provider.credentialsRef());
        }
        if (TYPES_THAT_SEND_NO_CREDENTIALS.contains(provider.type())) {
            return Optional.empty();
        }
        if (BEDROCK_TYPES.contains(provider.type())) {
            return provider.cloud().usesDefaultChain() ? Optional.empty() : unset(variables(
                    provider.cloud().awsAccessKeyIdEnvVar(), "awsAccessKeyIdEnvVar",
                    provider.cloud().awsSecretAccessKeyEnvVar(), "awsSecretAccessKeyEnvVar"));
        }
        if ("vertex".equals(provider.type())) {
            return missingVertexCredentials(provider.cloud());
        }
        if (AzureSettings.TYPE.equals(provider.type())) {
            return missingAzureCredentials(provider);
        }
        return unset(variables(provider.apiKeyEnvVar(), "apiKeyEnvVar"));
    }

    private Optional<String> missingStoredCredential(String credentialsRef) {
        String named = "stored credential '" + credentialsRef + "' (credentialsRef)";
        try {
            return storedCredentials.apply(credentialsRef).isPresent() ? Optional.empty() : Optional.of(named + " does not exist");
        } catch (RuntimeException e) {
            return Optional.of(named + " cannot be read: " + e.getMessage());
        }
    }

    private Optional<String> missingVertexCredentials(CloudSettings cloud) {
        if (cloud.usesDefaultChain()) {
            return Optional.empty();
        }
        if (cloud.serviceAccountEnvVar() == null) {
            return Optional.of("no service account is configured: set serviceAccountEnvVar, or credentials: default");
        }
        return unset(variables(cloud.serviceAccountEnvVar(), "serviceAccountEnvVar"));
    }

    private Optional<String> missingAzureCredentials(ProviderConfig provider) {
        AzureSettings azure = provider.azure();
        return switch (azure.credentials()) {
            case AzureSettings.CLIENT_SECRET -> unset(variables(
                    azure.tenantIdEnvVar(), "tenantIdEnvVar",
                    azure.clientIdEnvVar(), "clientIdEnvVar",
                    azure.clientSecretEnvVar(), "clientSecretEnvVar"));
            case AzureSettings.MANAGED_IDENTITY -> Optional.empty();
            default -> unset(variables(provider.apiKeyEnvVar(), "apiKeyEnvVar"));
        };
    }

    /** Variable name to the routing.yaml setting that names it, in the order given; a null name is a setting left out. */
    private static Map<String, String> variables(String... nameThenSetting) {
        Map<String, String> settingByVariable = new LinkedHashMap<>();
        for (int i = 0; i < nameThenSetting.length; i += 2) {
            if (nameThenSetting[i] != null) {
                settingByVariable.put(nameThenSetting[i], nameThenSetting[i + 1]);
            }
        }
        return settingByVariable;
    }

    private Optional<String> unset(Map<String, String> settingByVariable) {
        List<String> unset = settingByVariable.entrySet().stream()
                .filter(variable -> context.environmentVariable(variable.getKey()).isEmpty())
                .map(variable -> variable.getKey() + " (" + variable.getValue() + ")")
                .toList();
        if (unset.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(unset.size() == 1
                ? "environment variable " + unset.get(0) + " is not set"
                : "environment variables " + unset.stream().collect(Collectors.joining(" and ")) + " are not set");
    }
}
