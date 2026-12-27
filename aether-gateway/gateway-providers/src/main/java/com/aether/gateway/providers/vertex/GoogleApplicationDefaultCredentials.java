package com.aether.gateway.providers.vertex;

import com.aether.gateway.providers.cloudauth.Expiring;
import com.aether.gateway.providers.cloudauth.NoCloudCredentialsException;
import com.aether.gateway.providers.cloudauth.RefreshingCache;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Google Application Default Credentials, implemented without the Google
 * auth library: the file named by {@code GOOGLE_APPLICATION_CREDENTIALS}, then gcloud's
 * well-known ADC file, then the GCE/GKE metadata server. Files may hold a
 * service account key, gcloud user credentials, or an external account
 * (workload identity federation) with a file or URL subject token.
 */
public final class GoogleApplicationDefaultCredentials implements AccessTokens {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration METADATA_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration RETRY_WHEN_NONE_FOUND = Duration.ofMinutes(6);
    private static final String TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange";
    private static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";

    private final Map<String, String> env;
    private final Path home;
    private final GoogleCredentialEndpoints endpoints;
    private final Clock clock;
    private final RestClient rest;
    private final RestClient metadataRest;
    private final RefreshingCache<Optional<String>> cache;

    private GoogleApplicationDefaultCredentials(Map<String, String> env, Path home, GoogleCredentialEndpoints endpoints,
                                                Clock clock, RestClient.Builder restBuilder, Executor executor) {
        this.env = Map.copyOf(env);
        this.home = home;
        this.endpoints = endpoints;
        this.clock = clock;
        this.rest = restBuilder.build();
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(METADATA_TIMEOUT);
        factory.setReadTimeout(METADATA_TIMEOUT);
        this.metadataRest = restBuilder.clone().requestFactory(factory).build();
        this.cache = new RefreshingCache<>(this::fetch, clock, executor);
    }

    public static GoogleApplicationDefaultCredentials standard(Map<String, String> env, Path home, TokenEndpointPolicy policy, Clock clock) {
        return standard(env, home, policy, clock, RestClient.builder());
    }

    /** The standard chain, fetching tokens with this HTTP client so the caller decides its timeouts. */
    public static GoogleApplicationDefaultCredentials standard(Map<String, String> env, Path home, TokenEndpointPolicy policy, Clock clock,
                                                               RestClient.Builder restBuilder) {
        return standard(env, home, GoogleCredentialEndpoints.fromEnvironment(env, policy), clock, restBuilder,
                Executors.newVirtualThreadPerTaskExecutor());
    }

    public static GoogleApplicationDefaultCredentials standard(Map<String, String> env, Path home, GoogleCredentialEndpoints endpoints,
                                                               Clock clock, RestClient.Builder restBuilder, Executor executor) {
        return new GoogleApplicationDefaultCredentials(env, home, endpoints, clock, restBuilder, executor);
    }

    @Override
    public String accessToken() {
        return cache.get().orElseThrow(() -> new NoCloudCredentialsException(
                "No Google Application Default Credentials found (GOOGLE_APPLICATION_CREDENTIALS, gcloud ADC file, metadata server)"));
    }

    private Expiring<Optional<String>> fetch() {
        Instant now = clock.instant();
        return credentialsFile()
                .map(file -> fromFile(file, now))
                .or(() -> fromMetadataServer(now))
                .map(token -> new Expiring<>(Optional.of(token.value()), token.expiresAt()))
                .orElseGet(() -> new Expiring<>(Optional.empty(), now.plus(RETRY_WHEN_NONE_FOUND)));
    }

    private Optional<Path> credentialsFile() {
        String named = env.get("GOOGLE_APPLICATION_CREDENTIALS");
        if (named != null && !named.isBlank()) {
            return Optional.of(Path.of(named.strip()));
        }
        String gcloudConfig = env.get("CLOUDSDK_CONFIG");
        Path configDir = gcloudConfig == null || gcloudConfig.isBlank() ? home.resolve(".config/gcloud") : Path.of(gcloudConfig.strip());
        return Optional.of(configDir.resolve("application_default_credentials.json")).filter(Files::isReadable);
    }

    private Expiring<String> fromFile(Path file, Instant now) {
        JsonNode json = JSON.readTree(read(file));
        String type = json.path("type").asString("");
        return switch (type) {
            case "service_account" -> serviceAccount(json, now);
            case "authorized_user" -> authorizedUser(json, now);
            case "external_account" -> externalAccount(json, now);
            default -> throw new IllegalArgumentException("Unsupported Google credentials type '" + type + "' in " + file);
        };
    }

    private Expiring<String> serviceAccount(JsonNode json, Instant now) {
        ServiceAccountKey key = ServiceAccountKey.parse(json.toString());
        endpoints.tokenUrlCheck().accept(key.tokenUri());
        return ServiceAccountTokenSource.exchange(rest, key, now);
    }

    private Expiring<String> authorizedUser(JsonNode json, Instant now) {
        String tokenUri = json.path("token_uri").asString("https://oauth2.googleapis.com/token");
        endpoints.tokenUrlCheck().accept(tokenUri);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", "refresh_token");
        form.add("client_id", json.path("client_id").asString());
        form.add("client_secret", json.path("client_secret").asString());
        form.add("refresh_token", json.path("refresh_token").asString());
        return OAuthTokens.postForm(rest, tokenUri, form, now);
    }

    private Expiring<String> externalAccount(JsonNode json, Instant now) {
        String tokenUrl = json.path("token_url").asString("https://sts.googleapis.com/v1/token");
        endpoints.tokenUrlCheck().accept(tokenUrl);
        var form = new LinkedMultiValueMap<String, String>();
        form.add("grant_type", TOKEN_EXCHANGE);
        form.add("audience", json.path("audience").asString());
        form.add("scope", OAuthTokens.CLOUD_PLATFORM_SCOPE);
        form.add("requested_token_type", ACCESS_TOKEN_TYPE);
        form.add("subject_token_type", json.path("subject_token_type").asString());
        form.add("subject_token", subjectToken(json.path("credential_source")));
        Expiring<String> federated = OAuthTokens.postForm(rest, tokenUrl, form, now);
        String impersonationUrl = json.path("service_account_impersonation_url").asString(null);
        return impersonationUrl == null ? federated : impersonate(impersonationUrl, federated.value());
    }

    private Expiring<String> impersonate(String impersonationUrl, String federatedToken) {
        endpoints.tokenUrlCheck().accept(impersonationUrl);
        JsonNode response = rest.post()
                .uri(URI.create(impersonationUrl))
                .headers(headers -> headers.setBearerAuth(federatedToken))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("scope", List.of(OAuthTokens.CLOUD_PLATFORM_SCOPE)))
                .retrieve()
                .body(JsonNode.class);
        return new Expiring<>(response.path("accessToken").asString(), Instant.parse(response.path("expireTime").asString()));
    }

    private String subjectToken(JsonNode source) {
        String raw;
        if (source.hasNonNull("file")) {
            raw = read(Path.of(source.get("file").asString()));
        } else if (source.hasNonNull("url")) {
            raw = rest.get()
                    .uri(URI.create(source.get("url").asString()))
                    .headers(headers -> source.path("headers").properties()
                            .forEach(header -> headers.set(header.getKey(), header.getValue().asString())))
                    .retrieve()
                    .body(String.class);
        } else {
            throw new IllegalArgumentException("Unsupported external_account credential_source; only 'file' and 'url' sources are implemented");
        }
        JsonNode format = source.path("format");
        if ("json".equals(format.path("type").asString("text"))) {
            return JSON.readTree(raw).path(format.path("subject_token_field_name").asString()).asString();
        }
        return raw.strip();
    }

    private Optional<Expiring<String>> fromMetadataServer(Instant now) {
        try {
            JsonNode response = metadataRest.get()
                    .uri(URI.create(endpoints.metadataBase() + "/computeMetadata/v1/instance/service-accounts/default/token"))
                    .header("Metadata-Flavor", "Google")
                    .retrieve()
                    .body(JsonNode.class);
            return Optional.of(OAuthTokens.fromOAuthResponse(response, now));
        } catch (RestClientException e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            return Optional.empty();
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read Google credentials file " + file, e);
        }
    }

    @Override
    public String toString() {
        return "GoogleApplicationDefaultCredentials[credentials-file, gcloud-adc, metadata-server]";
    }
}
