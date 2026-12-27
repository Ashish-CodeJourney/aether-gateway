package com.aether.gateway.providers.cloudauth;

import com.aether.gateway.core.sigv4.AwsCredentials;
import com.aether.gateway.core.sigv4.AwsCredentialsProvider;
import org.springframework.web.client.RestClient;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * The AWS default credential chain, hand-rolled per ADR-011: environment
 * keys, the shared credentials/config profile, web identity (IRSA), the
 * ECS/EKS container endpoint, then EC2 instance metadata (IMDSv2). The
 * first source that yields credentials wins; temporary credentials are
 * cached and refreshed before they expire.
 */
public final class AwsDefaultCredentialChain implements AwsCredentialsProvider {

    private static final Duration RETRY_WHEN_NONE_FOUND = Duration.ofMinutes(1);

    private final RefreshingCache<Optional<AwsCredentials>> cache;

    private AwsDefaultCredentialChain(List<AwsCredentialSource> sources, Clock clock, Executor executor) {
        this.cache = new RefreshingCache<>(() -> firstAvailable(sources, clock), clock, executor);
    }

    public static AwsDefaultCredentialChain standard(Map<String, String> env, Path home, Clock clock) {
        return standard(env, home, clock, RestClient.builder());
    }

    /** The standard chain, fetching remote credentials with this HTTP client so the caller decides its timeouts (issue #193). */
    public static AwsDefaultCredentialChain standard(Map<String, String> env, Path home, Clock clock, RestClient.Builder restBuilder) {
        return standard(env, home, AwsCredentialEndpoints.aws(), clock, restBuilder, Executors.newVirtualThreadPerTaskExecutor());
    }

    public static AwsDefaultCredentialChain standard(Map<String, String> env, Path home, AwsCredentialEndpoints endpoints,
                                                     Clock clock, RestClient.Builder restBuilder, Executor executor) {
        return new AwsDefaultCredentialChain(List.of(
                AwsStaticSources.environment(env),
                AwsStaticSources.profile(env, home),
                AwsRemoteSources.webIdentity(env, endpoints, restBuilder),
                AwsRemoteSources.container(env, endpoints, restBuilder),
                AwsRemoteSources.instanceMetadata(env, endpoints, restBuilder)), clock, executor);
    }

    @Override
    public Optional<AwsCredentials> resolve() {
        return cache.get();
    }

    private static Expiring<Optional<AwsCredentials>> firstAvailable(List<AwsCredentialSource> sources, Clock clock) {
        return sources.stream()
                .map(AwsCredentialSource::fetch)
                .flatMap(Optional::stream)
                .findFirst()
                .map(found -> new Expiring<>(Optional.of(found.value()), found.expiresAt()))
                .orElseGet(() -> new Expiring<>(Optional.empty(),
                        clock.instant().plus(RefreshingCache.PREFETCH).plus(RETRY_WHEN_NONE_FOUND)));
    }

    @Override
    public String toString() {
        return "AwsDefaultCredentialChain[environment, profile, web-identity, container, instance-metadata]";
    }
}
