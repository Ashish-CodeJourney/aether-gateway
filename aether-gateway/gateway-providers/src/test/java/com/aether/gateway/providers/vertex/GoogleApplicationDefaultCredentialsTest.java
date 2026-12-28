package com.aether.gateway.providers.vertex;

import com.aether.gateway.providers.cloudauth.MovableClock;
import com.aether.gateway.providers.cloudauth.NoCloudCredentialsException;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoogleApplicationDefaultCredentialsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private final MockWebServer google = started();

    @TempDir
    Path home;

    private static MockWebServer started() {
        try {
            var server = new MockWebServer();
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @AfterEach
    void stop() throws IOException {
        google.shutdown();
    }

    private String stub(String path) {
        return google.url(path).toString();
    }

    private GoogleApplicationDefaultCredentials adc(Map<String, String> env, MovableClock clock, List<Runnable> background) {
        var endpoints = new GoogleCredentialEndpoints(stub("").replaceAll("/$", ""), url -> { });
        return GoogleApplicationDefaultCredentials.standard(env, home, endpoints, clock, RestClient.builder(), background::add);
    }

    private GoogleApplicationDefaultCredentials adc(Map<String, String> env) {
        return adc(env, new MovableClock(NOW), new ArrayList<>());
    }

    private Path file(String name, String content) throws IOException {
        Path path = home.resolve(name);
        Files.createDirectories(path.getParent());
        return Files.writeString(path, content);
    }

    private static MockResponse oauthToken(String value, int expiresIn) {
        return new MockResponse().setHeader("Content-Type", "application/json")
                .setBody("{\"access_token\":\"" + value + "\",\"expires_in\":" + expiresIn + ",\"token_type\":\"Bearer\"}");
    }

    private static Map<String, String> form(RecordedRequest request) {
        var fields = new HashMap<String, String>();
        for (String pair : request.getBody().readUtf8().split("&")) {
            String[] kv = pair.split("=", 2);
            fields.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        return fields;
    }

    private String externalAccount(String credentialSource, String impersonation) {
        return """
                {
                  "type": "external_account",
                  "audience": "//iam.googleapis.com/projects/123/locations/global/workloadIdentityPools/pool/providers/k8s",
                  "subject_token_type": "urn:ietf:params:oauth:token-type:jwt",
                  "token_url": "%s",
                  %s
                  "credential_source": %s
                }
                """.formatted(stub("/sts"), impersonation, credentialSource);
    }

    @Test
    void mintsATokenFromTheServiceAccountKeyNamedByGoogleApplicationCredentials() throws Exception {
        Path key = file("sa.json", ServiceAccountFixtures.json(stub("/token")));
        google.enqueue(oauthToken("sa-token", 3600));

        String token = adc(Map.of("GOOGLE_APPLICATION_CREDENTIALS", key.toString())).accessToken();

        assertThat(token).isEqualTo("sa-token");
        RecordedRequest recorded = google.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo("/token");
        assertThat(form(recorded)).containsEntry("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer");
    }

    @Test
    void refreshesAuthorizedUserCredentialsFromTheGcloudWellKnownFile() throws Exception {
        file(".config/gcloud/application_default_credentials.json", """
                {"type": "authorized_user", "client_id": "cid", "client_secret": "csecret", "refresh_token": "rtoken",
                 "token_uri": "%s"}
                """.formatted(stub("/oauth")));
        google.enqueue(oauthToken("user-token", 3600));

        assertThat(adc(Map.of()).accessToken()).isEqualTo("user-token");
        assertThat(form(google.takeRequest(5, TimeUnit.SECONDS)))
                .containsEntry("grant_type", "refresh_token")
                .containsEntry("client_id", "cid")
                .containsEntry("client_secret", "csecret")
                .containsEntry("refresh_token", "rtoken");
    }

    @Test
    void exchangesAFileSourcedWorkloadIdentityTokenAtGoogleSts() throws Exception {
        Path subject = file("k8s-token", "projected-sa-jwt\n");
        Path config = file("wif.json", externalAccount("{\"file\": \"" + subject + "\"}", ""));
        google.enqueue(oauthToken("federated-token", 3600));

        String token = adc(Map.of("GOOGLE_APPLICATION_CREDENTIALS", config.toString())).accessToken();

        assertThat(token).isEqualTo("federated-token");
        RecordedRequest sts = google.takeRequest(5, TimeUnit.SECONDS);
        assertThat(sts.getPath()).isEqualTo("/sts");
        assertThat(form(sts))
                .containsEntry("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
                .containsEntry("audience", "//iam.googleapis.com/projects/123/locations/global/workloadIdentityPools/pool/providers/k8s")
                .containsEntry("scope", "https://www.googleapis.com/auth/cloud-platform")
                .containsEntry("requested_token_type", "urn:ietf:params:oauth:token-type:access_token")
                .containsEntry("subject_token_type", "urn:ietf:params:oauth:token-type:jwt")
                .containsEntry("subject_token", "projected-sa-jwt");
    }

    @Test
    void readsAJsonSubjectTokenFromAUrlAndImpersonatesTheServiceAccount() throws Exception {
        String source = """
                {"url": "%s", "headers": {"Metadata": "True"},
                 "format": {"type": "json", "subject_token_field_name": "access_token"}}
                """.formatted(stub("/identity"));
        Path config = file("wif.json", externalAccount(source,
                "\"service_account_impersonation_url\": \"" + stub("/v1/projects/-/serviceAccounts/gw@p.iam.gserviceaccount.com:generateAccessToken") + "\","));
        google.enqueue(new MockResponse().setHeader("Content-Type", "application/json").setBody("{\"access_token\":\"azure-jwt\"}"));
        google.enqueue(oauthToken("federated-token", 3600));
        google.enqueue(new MockResponse().setHeader("Content-Type", "application/json")
                .setBody("{\"accessToken\":\"impersonated-token\",\"expireTime\":\"" + NOW.plus(Duration.ofHours(1)) + "\"}"));

        String token = adc(Map.of("GOOGLE_APPLICATION_CREDENTIALS", config.toString())).accessToken();

        assertThat(token).isEqualTo("impersonated-token");
        RecordedRequest identity = google.takeRequest(5, TimeUnit.SECONDS);
        assertThat(identity.getHeader("Metadata")).isEqualTo("True");
        assertThat(form(google.takeRequest(5, TimeUnit.SECONDS))).containsEntry("subject_token", "azure-jwt");
        RecordedRequest impersonate = google.takeRequest(5, TimeUnit.SECONDS);
        assertThat(impersonate.getPath()).endsWith(":generateAccessToken");
        assertThat(impersonate.getHeader("Authorization")).isEqualTo("Bearer federated-token");
        JsonNode body = JSON.readTree(impersonate.getBody().readUtf8());
        assertThat(body.get("scope").get(0).asString()).isEqualTo("https://www.googleapis.com/auth/cloud-platform");
    }

    @Test
    void refreshesAWorkloadIdentityTokenInTheBackgroundBeforeItExpires() throws Exception {
        Path subject = file("k8s-token", "first-jwt");
        Path config = file("wif.json", externalAccount("{\"file\": \"" + subject + "\"}", ""));
        google.enqueue(oauthToken("token-1", 3600));
        google.enqueue(oauthToken("token-2", 3600));
        var clock = new MovableClock(NOW);
        var background = new ArrayList<Runnable>();
        var adc = adc(Map.of("GOOGLE_APPLICATION_CREDENTIALS", config.toString()), clock, background);

        assertThat(adc.accessToken()).isEqualTo("token-1");
        Files.writeString(subject, "rotated-jwt");
        clock.advance(Duration.ofMinutes(57));
        assertThat(adc.accessToken()).isEqualTo("token-1");
        background.forEach(Runnable::run);

        assertThat(adc.accessToken()).isEqualTo("token-2");
        google.takeRequest(5, TimeUnit.SECONDS);
        assertThat(form(google.takeRequest(5, TimeUnit.SECONDS))).containsEntry("subject_token", "rotated-jwt");
    }

    @Test
    void refusesExternalAccountCredentialSourcesItDoesNotImplement() throws IOException {
        Path config = file("aws-wif.json", externalAccount("{\"environment_id\": \"aws1\", \"region_url\": \"x\"}", ""));

        assertThatThrownBy(() -> adc(Map.of("GOOGLE_APPLICATION_CREDENTIALS", config.toString())).accessToken())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("credential_source");
    }

    @Test
    void fetchesTheDefaultServiceAccountTokenFromTheMetadataServer() throws Exception {
        google.enqueue(oauthToken("gce-token", 3599));

        assertThat(adc(Map.of()).accessToken()).isEqualTo("gce-token");
        RecordedRequest recorded = google.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo("/computeMetadata/v1/instance/service-accounts/default/token");
        assertThat(recorded.getHeader("Metadata-Flavor")).isEqualTo("Google");
    }

    @Test
    void refetchesAMetadataTokenOnceItIsAboutToExpire() {
        google.enqueue(oauthToken("gce-1", 300));
        google.enqueue(oauthToken("gce-2", 3600));
        var clock = new MovableClock(NOW);
        var adc = adc(Map.of(), clock, new ArrayList<>());

        assertThat(adc.accessToken()).isEqualTo("gce-1");
        clock.advance(Duration.ofMinutes(4).plusSeconds(30));

        assertThat(adc.accessToken()).isEqualTo("gce-2");
    }

    @Test
    void reportsMissingCredentialsWhenNothingIsConfiguredAndThereIsNoMetadataServer() throws IOException {
        google.shutdown();

        assertThatThrownBy(() -> adc(Map.of()).accessToken()).isInstanceOf(NoCloudCredentialsException.class);
    }

    @Test
    void checksEveryTokenUrlAgainstTheTrustedHostPolicy() throws IOException {
        Path key = file("sa.json", ServiceAccountFixtures.json("http://attacker.example/token"));
        var endpoints = GoogleCredentialEndpoints.google(TokenEndpointPolicy.defaults());
        var adc = GoogleApplicationDefaultCredentials.standard(Map.of("GOOGLE_APPLICATION_CREDENTIALS", key.toString()),
                home, endpoints, new MovableClock(NOW), RestClient.builder(), Runnable::run);

        assertThatThrownBy(adc::accessToken).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("https");
        assertThat(google.getRequestCount()).isZero();
    }

    @Test
    void trustsGoogleStsAndIamCredentialsHostsByDefault() {
        var policy = TokenEndpointPolicy.defaults();

        policy.check("https://sts.googleapis.com/v1/token");
        policy.check("https://iamcredentials.googleapis.com/v1/projects/-/serviceAccounts/x:generateAccessToken");
    }

    @Test
    void aCallerInterruptedWhileTheMetadataServerIsSlowDoesNotLeaveTheNextCallerWithoutAToken() throws Exception {
        google.enqueue(oauthToken("too-late", 3600).setHeadersDelay(900, TimeUnit.MILLISECONDS));
        google.enqueue(oauthToken("metadata-token", 3600));
        var adc = adc(Map.of());
        var outcome = new AtomicReference<Object>();
        Thread givenUpOn = Thread.ofVirtual().start(() -> {
            try {
                outcome.set(adc.accessToken());
            } catch (RuntimeException e) {
                outcome.set(e);
            }
        });
        assertThat(google.takeRequest(5, TimeUnit.SECONDS)).isNotNull();

        givenUpOn.interrupt();

        assertThat(givenUpOn.join(Duration.ofSeconds(5))).isTrue();
        assertThat(outcome.get()).isInstanceOf(CancellationException.class);
        assertThat(adc.accessToken()).isEqualTo("metadata-token");
    }
}
