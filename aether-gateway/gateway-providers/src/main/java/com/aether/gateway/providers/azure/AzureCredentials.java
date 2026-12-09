package com.aether.gateway.providers.azure;

import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Clock;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Builds an {@code azure-openai} provider's {@link AzureCredential} from
 * the environment. A supplied API key (from the env var, a stored
 * credential or a bring-your-own-key mapping) always wins. Otherwise
 * Entra ID: client credentials against the Microsoft authority (or
 * {@code AZURE_AUTHORITY_HOST}), whose token URL must be https, on a
 * trusted host and pass the SSRF check; or managed identity, through the
 * platform's {@code IDENTITY_ENDPOINT} or the instance metadata service.
 * Missing client-credential variables fail each request, naming them, so
 * a chain can fail over instead of the whole routing file being refused.
 */
public final class AzureCredentials {

    public static final String TOKEN_HOSTS_SETTING = "AETHER_AZURE_TOKEN_HOSTS";
    static final String AUTHORITY_HOST = "AZURE_AUTHORITY_HOST";
    private static final String DEFAULT_AUTHORITY = "https://login.microsoftonline.com";
    private static final Set<String> MICROSOFT_AUTHORITIES = Set.of(
            "login.microsoftonline.com", "login.microsoftonline.us", "login.chinacloudapi.cn", "login.partner.microsoftonline.cn");
    private static final Pattern TENANT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.-]*");

    private AzureCredentials() {
    }

    public static AzureCredential resolve(AzureAuthSettings auth, String apiKey, Map<String, String> env,
                                          Consumer<String> tokenUrlValidator, Clock clock, RestClient.Builder restBuilder) {
        if (apiKey != null && !apiKey.isBlank()) {
            return AzureCredential.apiKey(apiKey);
        }
        return switch (auth.mode()) {
            case AzureAuthSettings.CLIENT_SECRET -> clientSecret(auth, env, tokenUrlValidator, clock, restBuilder);
            case AzureAuthSettings.MANAGED_IDENTITY -> managedIdentity(auth, env, clock, restBuilder);
            default -> AzureCredential.apiKey(null);
        };
    }

    private static AzureCredential clientSecret(AzureAuthSettings auth, Map<String, String> env, Consumer<String> tokenUrlValidator,
                                                Clock clock, RestClient.Builder restBuilder) {
        String tenant = value(env, auth.tenantIdEnvVar());
        String clientId = value(env, auth.clientIdEnvVar());
        String secret = value(env, auth.clientSecretEnvVar());
        if (tenant == null || clientId == null || secret == null) {
            String message = "Microsoft Entra ID client credentials need " + auth.tenantIdEnvVar() + ", " + auth.clientIdEnvVar()
                    + " and " + auth.clientSecretEnvVar() + " to be set";
            return headers -> {
                throw new IllegalStateException(message);
            };
        }
        if (!TENANT.matcher(tenant).matches()) {
            throw new IllegalArgumentException(auth.tenantIdEnvVar() + " must be a tenant ID or domain name");
        }
        String tokenUrl = authority(env) + "/" + tenant + "/oauth2/v2.0/token";
        tokenUrlValidator.accept(tokenUrl);
        return AzureCredential.entra(EntraTokens.clientCredentials(tokenUrl, clientId, secret, clock, restBuilder));
    }

    private static AzureCredential managedIdentity(AzureAuthSettings auth, Map<String, String> env, Clock clock,
                                                   RestClient.Builder restBuilder) {
        String platformEndpoint = value(env, "IDENTITY_ENDPOINT");
        String identityHeader = value(env, "IDENTITY_HEADER");
        boolean appService = platformEndpoint != null && identityHeader != null;
        return AzureCredential.entra(EntraTokens.managedIdentity(
                appService ? platformEndpoint : EntraTokens.IMDS_TOKEN_URL,
                appService ? identityHeader : null,
                value(env, auth.clientIdEnvVar()),
                clock, restBuilder));
    }

    private static String authority(Map<String, String> env) {
        String configured = value(env, AUTHORITY_HOST);
        String authority = configured == null ? DEFAULT_AUTHORITY : configured.replaceAll("/+$", "");
        URI uri;
        try {
            uri = URI.create(authority);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(AUTHORITY_HOST + " is not a valid URL: " + authority, e);
        }
        if (!"https".equals(uri.getScheme())) {
            throw new IllegalArgumentException("Microsoft Entra ID authority must use https: " + authority);
        }
        if (uri.getHost() == null || !trustedHosts(env).contains(uri.getHost())) {
            throw new IllegalArgumentException("Microsoft Entra ID authority host " + uri.getHost()
                    + " is not trusted; add it to " + TOKEN_HOSTS_SETTING + " to trust it");
        }
        return authority;
    }

    private static Set<String> trustedHosts(Map<String, String> env) {
        String extra = value(env, TOKEN_HOSTS_SETTING);
        Stream<String> configured = extra == null ? Stream.empty() : Stream.of(extra.split(",")).map(String::strip);
        return Stream.concat(configured, MICROSOFT_AUTHORITIES.stream()).collect(Collectors.toSet());
    }

    private static String value(Map<String, String> env, String name) {
        String value = name == null ? null : env.get(name);
        return value == null || value.isBlank() ? null : value;
    }
}
