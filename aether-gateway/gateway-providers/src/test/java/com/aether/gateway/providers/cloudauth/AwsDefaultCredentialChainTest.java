package com.aether.gateway.providers.cloudauth;

import com.aether.gateway.core.sigv4.AwsCredentials;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AwsDefaultCredentialChainTest {

    private static final Instant NOW = Instant.parse("2026-12-01T10:00:00Z");

    private final MockWebServer metadata = started();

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
        metadata.shutdown();
    }

    private String stub() {
        return "http://" + metadata.getHostName() + ":" + metadata.getPort();
    }

    private AwsCredentialEndpoints endpoints() {
        return new AwsCredentialEndpoints(stub() + "/sts", stub(), stub());
    }

    private AwsDefaultCredentialChain chain(Map<String, String> env, MovableClock clock, List<Runnable> background) {
        return AwsDefaultCredentialChain.standard(env, home, endpoints(), clock, RestClient.builder(), background::add);
    }

    private AwsDefaultCredentialChain chain(Map<String, String> env) {
        return chain(env, new MovableClock(NOW), new ArrayList<>());
    }

    private static Map<String, String> imdsDisabled(Map<String, String> env) {
        var copy = new java.util.HashMap<>(env);
        copy.put("AWS_EC2_METADATA_DISABLED", "true");
        return Map.copyOf(copy);
    }

    private static String stsResponse(String keyId, Instant expiration) {
        return """
                <AssumeRoleWithWebIdentityResponse xmlns="https://sts.amazonaws.com/doc/2011-06-15/">
                  <AssumeRoleWithWebIdentityResult>
                    <Credentials>
                      <AccessKeyId>%s</AccessKeyId>
                      <SecretAccessKey>sts-secret</SecretAccessKey>
                      <SessionToken>sts-token</SessionToken>
                      <Expiration>%s</Expiration>
                    </Credentials>
                  </AssumeRoleWithWebIdentityResult>
                </AssumeRoleWithWebIdentityResponse>
                """.formatted(keyId, expiration);
    }

    private static MockResponse metadataJson(String keyId, Instant expiration) {
        return new MockResponse().setHeader("Content-Type", "application/json").setBody("""
                {"Code":"Success","AccessKeyId":"%s","SecretAccessKey":"meta-secret","Token":"meta-token","Expiration":"%s"}
                """.formatted(keyId, expiration));
    }

    private static Map<String, String> form(RecordedRequest request) {
        var fields = new java.util.HashMap<String, String>();
        for (String pair : request.getBody().readUtf8().split("&")) {
            String[] kv = pair.split("=", 2);
            fields.put(URLDecoder.decode(kv[0], StandardCharsets.UTF_8), URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
        }
        return fields;
    }

    @Test
    void prefersStaticKeysFromTheEnvironment() {
        var resolved = chain(imdsDisabled(Map.of(
                "AWS_ACCESS_KEY_ID", "AKIAENV",
                "AWS_SECRET_ACCESS_KEY", "env-secret",
                "AWS_SESSION_TOKEN", "env-token"))).resolve();

        assertThat(resolved).contains(new AwsCredentials("AKIAENV", "env-secret", "env-token"));
        assertThat(metadata.getRequestCount()).isZero();
    }

    @Test
    void readsTheNamedProfileFromTheSharedCredentialsFile() throws IOException {
        Files.createDirectories(home.resolve(".aws"));
        Files.writeString(home.resolve(".aws/credentials"), """
                [default]
                aws_access_key_id = AKIADEFAULT
                aws_secret_access_key = default-secret

                [prod]
                aws_access_key_id = AKIAPROD
                aws_secret_access_key = prod-secret
                aws_session_token = prod-token
                """);

        assertThat(chain(imdsDisabled(Map.of())).resolve())
                .contains(new AwsCredentials("AKIADEFAULT", "default-secret", null));
        assertThat(chain(imdsDisabled(Map.of("AWS_PROFILE", "prod"))).resolve())
                .contains(new AwsCredentials("AKIAPROD", "prod-secret", "prod-token"));
    }

    @Test
    void readsStaticKeysFromAProfileInTheConfigFileAtAnOverriddenPath() throws IOException {
        Path config = Files.writeString(home.resolve("aws-config"), """
                [profile staging]
                region = eu-west-1
                aws_access_key_id = AKIASTAGING
                aws_secret_access_key = staging-secret
                """);

        var resolved = chain(imdsDisabled(Map.of("AWS_PROFILE", "staging", "AWS_CONFIG_FILE", config.toString()))).resolve();

        assertThat(resolved).contains(new AwsCredentials("AKIASTAGING", "staging-secret", null));
    }

    @Test
    void exchangesAWebIdentityTokenForRoleCredentialsAtSts() throws Exception {
        Path tokenFile = Files.writeString(home.resolve("token"), "eks-projected-jwt\n");
        metadata.enqueue(new MockResponse().setBody(stsResponse("ASIAWEBID", NOW.plus(Duration.ofHours(1)))));

        var resolved = chain(imdsDisabled(Map.of(
                "AWS_WEB_IDENTITY_TOKEN_FILE", tokenFile.toString(),
                "AWS_ROLE_ARN", "arn:aws:iam::123456789012:role/gateway",
                "AWS_ROLE_SESSION_NAME", "gw-pod"))).resolve();

        assertThat(resolved).contains(new AwsCredentials("ASIAWEBID", "sts-secret", "sts-token"));
        RecordedRequest sts = metadata.takeRequest(5, TimeUnit.SECONDS);
        assertThat(sts.getMethod()).isEqualTo("POST");
        assertThat(sts.getPath()).isEqualTo("/sts");
        assertThat(sts.getHeader("Authorization")).isNull();
        assertThat(form(sts)).containsEntry("Action", "AssumeRoleWithWebIdentity")
                .containsEntry("Version", "2011-06-15")
                .containsEntry("RoleArn", "arn:aws:iam::123456789012:role/gateway")
                .containsEntry("RoleSessionName", "gw-pod")
                .containsEntry("WebIdentityToken", "eks-projected-jwt");
    }

    @Test
    void reReadsTheWebIdentityTokenFileAndRefreshesInTheBackgroundBeforeExpiry() throws Exception {
        Path tokenFile = Files.writeString(home.resolve("token"), "first-jwt");
        metadata.enqueue(new MockResponse().setBody(stsResponse("ASIAFIRST", NOW.plus(Duration.ofHours(1)))));
        metadata.enqueue(new MockResponse().setBody(stsResponse("ASIASECOND", NOW.plus(Duration.ofHours(2)))));
        var clock = new MovableClock(NOW);
        var background = new ArrayList<Runnable>();
        var chain = chain(imdsDisabled(Map.of(
                "AWS_WEB_IDENTITY_TOKEN_FILE", tokenFile.toString(),
                "AWS_ROLE_ARN", "arn:aws:iam::123456789012:role/gateway")), clock, background);

        assertThat(chain.resolve().map(AwsCredentials::accessKeyId)).contains("ASIAFIRST");
        Files.writeString(tokenFile, "rotated-jwt");
        clock.advance(Duration.ofMinutes(56));
        assertThat(chain.resolve().map(AwsCredentials::accessKeyId)).contains("ASIAFIRST");
        background.forEach(Runnable::run);

        assertThat(chain.resolve().map(AwsCredentials::accessKeyId)).contains("ASIASECOND");
        metadata.takeRequest(5, TimeUnit.SECONDS);
        assertThat(form(metadata.takeRequest(5, TimeUnit.SECONDS))).containsEntry("WebIdentityToken", "rotated-jwt");
    }

    @Test
    void fetchesContainerCredentialsFromTheEcsRelativeUri() throws Exception {
        metadata.enqueue(metadataJson("ASIAECS", NOW.plus(Duration.ofHours(6))));

        var resolved = chain(imdsDisabled(Map.of("AWS_CONTAINER_CREDENTIALS_RELATIVE_URI", "/v2/credentials/abc"))).resolve();

        assertThat(resolved).contains(new AwsCredentials("ASIAECS", "meta-secret", "meta-token"));
        assertThat(metadata.takeRequest(5, TimeUnit.SECONDS).getPath()).isEqualTo("/v2/credentials/abc");
    }

    @Test
    void sendsTheAuthorizationTokenFromAFileToAFullContainerCredentialsUri() throws Exception {
        Path authFile = Files.writeString(home.resolve("eks-pod-identity-token"), "pod-identity-token\n");
        metadata.enqueue(metadataJson("ASIAPODID", NOW.plus(Duration.ofHours(6))));

        var resolved = chain(imdsDisabled(Map.of(
                "AWS_CONTAINER_CREDENTIALS_FULL_URI", stub() + "/v1/credentials",
                "AWS_CONTAINER_AUTHORIZATION_TOKEN_FILE", authFile.toString()))).resolve();

        assertThat(resolved.map(AwsCredentials::accessKeyId)).contains("ASIAPODID");
        RecordedRequest recorded = metadata.takeRequest(5, TimeUnit.SECONDS);
        assertThat(recorded.getPath()).isEqualTo("/v1/credentials");
        assertThat(recorded.getHeader("Authorization")).isEqualTo("pod-identity-token");
    }

    @Test
    void refusesAFullContainerCredentialsUriOnAnArbitraryPlainHttpHost() {
        var chain = chain(imdsDisabled(Map.of("AWS_CONTAINER_CREDENTIALS_FULL_URI", "http://internal.example.com/creds")));

        assertThatThrownBy(chain::resolve)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("AWS_CONTAINER_CREDENTIALS_FULL_URI");
    }

    @Test
    void fetchesInstanceRoleCredentialsFromImdsV2() throws Exception {
        metadata.enqueue(new MockResponse().setBody("imds-session-token"));
        metadata.enqueue(new MockResponse().setBody("gateway-role\n"));
        metadata.enqueue(metadataJson("ASIAEC2", NOW.plus(Duration.ofHours(6))));

        var resolved = chain(Map.of()).resolve();

        assertThat(resolved).contains(new AwsCredentials("ASIAEC2", "meta-secret", "meta-token"));
        RecordedRequest token = metadata.takeRequest(5, TimeUnit.SECONDS);
        assertThat(token.getMethod()).isEqualTo("PUT");
        assertThat(token.getPath()).isEqualTo("/latest/api/token");
        assertThat(token.getHeader("X-aws-ec2-metadata-token-ttl-seconds")).isEqualTo("21600");
        RecordedRequest role = metadata.takeRequest(5, TimeUnit.SECONDS);
        assertThat(role.getPath()).isEqualTo("/latest/meta-data/iam/security-credentials/");
        assertThat(role.getHeader("X-aws-ec2-metadata-token")).isEqualTo("imds-session-token");
        RecordedRequest credentials = metadata.takeRequest(5, TimeUnit.SECONDS);
        assertThat(credentials.getPath()).isEqualTo("/latest/meta-data/iam/security-credentials/gateway-role");
        assertThat(credentials.getHeader("X-aws-ec2-metadata-token")).isEqualTo("imds-session-token");
    }

    @Test
    void refreshesInstanceCredentialsSynchronouslyOnceTheyAreAboutToExpire() {
        metadata.enqueue(new MockResponse().setBody("t1"));
        metadata.enqueue(new MockResponse().setBody("role"));
        metadata.enqueue(metadataJson("ASIAOLD", NOW.plus(Duration.ofMinutes(10))));
        metadata.enqueue(new MockResponse().setBody("t2"));
        metadata.enqueue(new MockResponse().setBody("role"));
        metadata.enqueue(metadataJson("ASIANEW", NOW.plus(Duration.ofHours(6))));
        var clock = new MovableClock(NOW);
        var chain = chain(Map.of(), clock, new ArrayList<>());

        assertThat(chain.resolve().map(AwsCredentials::accessKeyId)).contains("ASIAOLD");
        clock.advance(Duration.ofMinutes(9).plusSeconds(30));

        assertThat(chain.resolve().map(AwsCredentials::accessKeyId)).contains("ASIANEW");
    }

    @Test
    void resolvesNothingWhenNoSourceApplies() {
        assertThat(chain(imdsDisabled(Map.of())).resolve()).isEqualTo(Optional.empty());
    }

    @Test
    void resolvesNothingWhenTheInstanceMetadataServiceIsUnreachable() throws IOException {
        metadata.shutdown();

        assertThat(chain(Map.of()).resolve()).isEmpty();
    }

    @Test
    void neverPrintsSecretsWhenTheChainIsLogged() {
        var chain = chain(imdsDisabled(Map.of("AWS_ACCESS_KEY_ID", "AKIAENV", "AWS_SECRET_ACCESS_KEY", "env-secret")));
        chain.resolve();

        assertThat(chain.toString()).doesNotContain("env-secret");
    }

    @Test
    void aCallerInterruptedWhileTheInstanceMetadataServiceIsSlowDoesNotLeaveTheNextCallerWithoutCredentials() throws Exception {
        metadata.enqueue(new MockResponse().setBody("t1").setHeadersDelay(900, TimeUnit.MILLISECONDS));
        metadata.enqueue(new MockResponse().setBody("t2"));
        metadata.enqueue(new MockResponse().setBody("role"));
        metadata.enqueue(metadataJson("ASIAEC2", NOW.plus(Duration.ofHours(6))));
        var chain = chain(Map.of());
        var outcome = new AtomicReference<Object>();
        Thread givenUpOn = Thread.ofVirtual().start(() -> {
            try {
                outcome.set(chain.resolve());
            } catch (RuntimeException e) {
                outcome.set(e);
            }
        });
        assertThat(metadata.takeRequest(5, TimeUnit.SECONDS)).isNotNull();

        givenUpOn.interrupt();

        assertThat(givenUpOn.join(Duration.ofSeconds(5))).isTrue();
        assertThat(outcome.get()).isInstanceOf(CancellationException.class);
        assertThat(chain.resolve().map(AwsCredentials::accessKeyId)).contains("ASIAEC2");
    }

    @Test
    void anInterruptedLookupAtTheInstanceMetadataServiceIsNotAnAnswerThatThereAreNoCredentials() throws Exception {
        metadata.enqueue(new MockResponse().setBody("t1").setHeadersDelay(900, TimeUnit.MILLISECONDS));
        var source = AwsRemoteSources.instanceMetadata(Map.of(), endpoints(), RestClient.builder());
        var outcome = new AtomicReference<Object>();
        Thread givenUpOn = Thread.ofVirtual().start(() -> {
            try {
                outcome.set(source.fetch());
            } catch (RuntimeException e) {
                outcome.set(e);
            }
        });
        assertThat(metadata.takeRequest(5, TimeUnit.SECONDS)).isNotNull();

        givenUpOn.interrupt();

        assertThat(givenUpOn.join(Duration.ofSeconds(5))).isTrue();
        assertThat(outcome.get()).isInstanceOf(RuntimeException.class);
    }
}
