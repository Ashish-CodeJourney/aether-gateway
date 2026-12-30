package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.domain.EmbeddingResponse;
import com.aether.gateway.core.domain.FailureClassifier;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ProviderStreamException;
import com.aether.gateway.core.domain.RequestParameter;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.domain.timeout.TimeoutOverrides;
import com.aether.gateway.core.domain.timeout.UpstreamLimit;
import com.aether.gateway.core.domain.timeout.UpstreamTimeouts;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #199: starting up does not depend on DNS. A provider whose host
 * does not resolve when the routing file is first loaded is kept,
 * warned about and marked unverified; the address check it could not
 * have then runs before it is ever called, and again as its addresses
 * change. Nothing is sent to a host until its addresses have passed.
 */
class RoutingPolicyRepositoryAddressTest {

    private static final String PUBLIC = "93.184.216.34";
    private static final String PRIVATE = "10.1.2.3";
    private static final String METADATA = "169.254.169.254";

    private static final String ONE_PROVIDER = """
            providers:
              primary:
                type: openai
                baseUrl: https://models.example.test/v1
                apiKeyEnvVar: MODELS_KEY
              local:
                type: echo
            routes: []
            """;

    /** Counts what reaches it, on every kind of call. */
    private static final class Upstream implements ProviderAdapter {
        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public String providerName() {
            return "primary";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return new ProviderResponse.ProviderError("stub", "reached upstream", 500, false);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            calls.incrementAndGet();
            return JdkFlowAdapter.publisherToFlowPublisher(Flux.just(new ProviderResponse.StreamChunk("s", 0, "reached upstream", true)));
        }

        @Override
        public Set<RequestParameter> ignoredParameters(ChatCompletionRequest request) {
            return Set.of(RequestParameter.SEED);
        }

        @Override
        public EmbeddingOutcome embed(EmbeddingRequest request) {
            calls.incrementAndGet();
            return new EmbeddingOutcome.Success(new EmbeddingResponse(request.model(), List.of(), 1));
        }
    }

    @TempDir
    Path tempDir;

    private final Map<String, String[]> dns = new HashMap<>();
    private final AtomicInteger lookups = new AtomicInteger();
    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2027-01-01T00:00:00Z"));
    private final List<String> warnings = new ArrayList<>();
    private final Upstream upstream = new Upstream();
    private final CountDownLatch slowLookupStarted = new CountDownLatch(1);
    private final AtomicReference<CountDownLatch> slowLookup = new AtomicReference<>();

    private InetAddress[] resolve(String host) throws UnknownHostException {
        lookups.incrementAndGet();
        CountDownLatch held = slowLookup.get();
        if (held != null) {
            slowLookupStarted.countDown();
            try {
                held.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        String[] addresses = dns.get(host);
        if (addresses == null) {
            throw new UnknownHostException(host + ": Temporary failure in name resolution");
        }
        InetAddress[] resolved = new InetAddress[addresses.length];
        for (int i = 0; i < addresses.length; i++) {
            resolved[i] = InetAddress.getByName(addresses[i]);
        }
        return resolved;
    }

    private RoutingLoadOptions options() {
        return RoutingLoadOptions.defaults().reportingWarningsTo(warnings::add).resolvingHostsWith(this::resolve).tellingTimeWith(now::get);
    }

    private RoutingPolicyRepository load(String yaml) throws IOException {
        return load(yaml, options());
    }

    private RoutingPolicyRepository load(String yaml, RoutingLoadOptions options) throws IOException {
        return new RoutingPolicyRepository(Files.writeString(tempDir.resolve("routing.yaml"), yaml),
                cfg -> cfg.name().equals("primary") ? upstream : new Upstream(), options);
    }

    private void later(Duration duration) {
        now.updateAndGet(instant -> instant.plus(duration));
    }

    private static ChatCompletionRequest chat() {
        return new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false);
    }

    private static ProviderResponse.ProviderError errorOf(ProviderResponse response) {
        return (ProviderResponse.ProviderError) response;
    }

    @Test
    void aHostThatDoesNotResolveAtStartupDoesNotStopTheLoadAndIsWarnedAboutOnce() throws IOException {
        RoutingPolicyRepository repository = load(ONE_PROVIDER);

        assertThat(repository.adapterFor("primary")).isPresent();
        assertThat(warnings).singleElement().asString()
                .contains("Provider 'primary' base URL host could not be resolved: models.example.test")
                .contains("provider_unreachable");
        assertThat(repository.providerProblems()).containsExactly(new ProviderProblem("primary", ProviderProblem.Kind.ADDRESS_UNVERIFIED,
                "Provider 'primary' base URL host could not be resolved: models.example.test"));
    }

    @Test
    void anUnverifiedProviderIsNeverCalledAndFailsFastAsUnreachableOnEveryKindOfCall() throws IOException {
        ProviderAdapter primary = load(ONE_PROVIDER).adapterFor("primary").orElseThrow();

        ProviderResponse.ProviderError chat = errorOf(primary.invoke(chat()));
        Object stream = JdkFlowAdapter.flowPublisherToFlux(primary.invokeStreaming(chat())).cast(Object.class)
                .onErrorResume(Flux::just).blockLast(Duration.ofSeconds(5));
        EmbeddingOutcome embeddings = primary.embed(new EmbeddingRequest("m1", List.of("hi"), null));

        assertThat(chat.errorCode()).isEqualTo("provider_unreachable");
        assertThat(chat.httpStatus()).isEqualTo(502);
        assertThat(FailureClassifier.failsOver(chat)).isTrue();
        assertThat(chat.message()).contains("models.example.test");
        assertThat(stream).isInstanceOfSatisfying(ProviderStreamException.class,
                failure -> assertThat(failure.errorCode()).isEqualTo("provider_unreachable"));
        assertThat(embeddings).isInstanceOfSatisfying(EmbeddingOutcome.Failure.class,
                failure -> assertThat(failure.error().errorCode()).isEqualTo("provider_unreachable"));
        assertThat(primary.countInputTokens(chat())).isEmpty();
        assertThat(primary.batches()).isEmpty();
        assertThat(upstream.calls.get()).isZero();
    }

    @Test
    void whatAProviderIgnoresIsKnownWhetherOrNotItsAddressIs() throws IOException {
        assertThat(load(ONE_PROVIDER).adapterFor("primary").orElseThrow().ignoredParameters(chat())).containsExactly(RequestParameter.SEED);
    }

    @Test
    void onceTheHostResolvesToAPublicAddressTheProviderIsCalled() throws IOException {
        RoutingPolicyRepository repository = load(ONE_PROVIDER);
        ProviderAdapter primary = repository.adapterFor("primary").orElseThrow();
        primary.invoke(chat());

        dns.put("models.example.test", new String[] {PUBLIC});
        later(Duration.ofSeconds(6));

        assertThat(errorOf(primary.invoke(chat())).message()).isEqualTo("reached upstream");
        assertThat(upstream.calls.get()).isEqualTo(1);
        assertThat(repository.providerProblems()).isEmpty();
    }

    @Test
    void aHostThatStartsResolvingToAPrivateAddressIsStillNeverCalled() throws IOException {
        RoutingPolicyRepository repository = load(ONE_PROVIDER);
        ProviderAdapter primary = repository.adapterFor("primary").orElseThrow();
        warnings.clear();

        dns.put("models.example.test", new String[] {PUBLIC, PRIVATE});
        later(Duration.ofSeconds(6));
        ProviderResponse.ProviderError first = errorOf(primary.invoke(chat()));
        ProviderResponse.ProviderError second = errorOf(primary.invoke(chat()));

        assertThat(first.errorCode()).isEqualTo("provider_unreachable");
        assertThat(second.errorCode()).isEqualTo("provider_unreachable");
        assertThat(upstream.calls.get()).isZero();
        assertThat(warnings).singleElement().asString()
                .contains("Provider 'primary' base URL resolves to a private/reserved address (10.1.2.3)")
                .contains("aether.security.allowed-provider-hosts");
        assertThat(repository.providerProblems()).singleElement().satisfies(problem -> {
            assertThat(problem.kind()).isEqualTo(ProviderProblem.Kind.ADDRESS_REFUSED);
            assertThat(problem.detail()).contains("10.1.2.3");
        });
    }

    @Test
    void aLateResolvingHostOnAnAllowListedRangeIsCalled() throws IOException {
        ProviderAdapter primary = load(ONE_PROVIDER, options().allowing(AllowedProviderHosts.parse("10.1.0.0/16")))
                .adapterFor("primary").orElseThrow();

        dns.put("models.example.test", new String[] {PRIVATE});
        later(Duration.ofSeconds(6));

        assertThat(errorOf(primary.invoke(chat())).message()).isEqualTo("reached upstream");
    }

    @Test
    void aVerifiedHostIsCheckedAgainAndRefusedWhenItsAddressesTurnPrivate() throws IOException {
        dns.put("models.example.test", new String[] {PUBLIC});
        RoutingPolicyRepository repository = load(ONE_PROVIDER);
        ProviderAdapter primary = repository.adapterFor("primary").orElseThrow();
        assertThat(errorOf(primary.invoke(chat())).message()).isEqualTo("reached upstream");

        dns.put("models.example.test", new String[] {PRIVATE});
        later(Duration.ofSeconds(31));

        assertThat(errorOf(primary.invoke(chat())).errorCode()).isEqualTo("provider_unreachable");
        assertThat(upstream.calls.get()).isEqualTo(1);
        assertThat(warnings).singleElement().asString().contains("10.1.2.3");

        dns.put("models.example.test", new String[] {PUBLIC});
        later(Duration.ofSeconds(6));

        assertThat(errorOf(primary.invoke(chat())).message()).isEqualTo("reached upstream");
        assertThat(repository.providerProblems()).isEmpty();
    }

    @Test
    void aTrustedNameThatStartsResolvingToAMetadataAddressIsRefused() throws IOException {
        dns.put("models.example.test", new String[] {PRIVATE});
        ProviderAdapter primary = load(ONE_PROVIDER, options().allowing(AllowedProviderHosts.parse("models.example.test")))
                .adapterFor("primary").orElseThrow();
        assertThat(errorOf(primary.invoke(chat())).message()).isEqualTo("reached upstream");

        dns.put("models.example.test", new String[] {METADATA});
        later(Duration.ofSeconds(31));

        assertThat(errorOf(primary.invoke(chat())).errorCode()).isEqualTo("provider_unreachable");
        assertThat(upstream.calls.get()).isEqualTo(1);
    }

    @Test
    void aTrustedNameThatDoesNotResolveIsStillCalledBecauseTheOperatorVouchedForTheName() throws IOException {
        RoutingPolicyRepository repository = load(ONE_PROVIDER, options().allowing(AllowedProviderHosts.parse("models.example.test")));

        assertThat(errorOf(repository.adapterFor("primary").orElseThrow().invoke(chat())).message()).isEqualTo("reached upstream");
        assertThat(warnings).isEmpty();
        assertThat(repository.providerProblems()).isEmpty();
    }

    @Test
    void theCheckIsCachedBrieflySoACallDoesNotCostALookup() throws IOException {
        dns.put("models.example.test", new String[] {PUBLIC});
        ProviderAdapter primary = load(ONE_PROVIDER).adapterFor("primary").orElseThrow();
        int afterLoad = lookups.get();

        for (int i = 0; i < 50; i++) {
            primary.invoke(chat());
        }
        assertThat(lookups.get()).isEqualTo(afterLoad);

        later(Duration.ofSeconds(31));
        primary.invoke(chat());
        primary.invoke(chat());

        assertThat(lookups.get()).isEqualTo(afterLoad + 1);
    }

    @Test
    void aLookupThatFailsAfterTheHostWasVerifiedDoesNotTakeTheProviderAway() throws IOException {
        dns.put("models.example.test", new String[] {PUBLIC});
        RoutingPolicyRepository repository = load(ONE_PROVIDER);
        ProviderAdapter primary = repository.adapterFor("primary").orElseThrow();

        dns.remove("models.example.test");
        later(Duration.ofSeconds(31));

        assertThat(errorOf(primary.invoke(chat())).message()).isEqualTo("reached upstream");
        assertThat(repository.providerProblems()).isEmpty();
    }

    @Test
    void aHostThatResolvesToAPrivateAddressStillStopsTheLoad() {
        dns.put("models.example.test", new String[] {PRIVATE});

        assertThatThrownBy(() -> load(ONE_PROVIDER))
                .isInstanceOf(SsrfProtectionException.class)
                .isNotInstanceOf(UnresolvableProviderHostException.class)
                .hasMessageContaining("10.1.2.3");
    }

    @Test
    void anExplicitReloadStaysStrictAboutAHostThatDoesNotResolve() throws IOException {
        dns.put("models.example.test", new String[] {PUBLIC});
        RoutingPolicyRepository repository = load(ONE_PROVIDER);
        Files.writeString(tempDir.resolve("routing.yaml"), ONE_PROVIDER.replace("models.example.test", "typo.example.test")
                .replace("  local:", "  added:\n    type: echo\n  local:"));

        assertThatThrownBy(repository::reload)
                .isInstanceOf(UnresolvableProviderHostException.class)
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("Provider 'primary' base URL host could not be resolved: typo.example.test");
        assertThat(repository.adapterFor("added")).isEmpty();
        assertThat(errorOf(repository.adapterFor("primary").orElseThrow().invoke(chat())).message()).isEqualTo("reached upstream");
    }

    @Test
    void aProviderWhoseTokenEndpointDoesNotResolveAtStartupIsBuiltOnceItDoes() throws IOException {
        dns.put("models.example.test", new String[] {PUBLIC});
        AtomicReference<String> tokenHost = new AtomicReference<>();
        Function<ProviderConfig, ProviderAdapter> buildsOnlyWhenTheTokenHostResolves = cfg -> {
            if (cfg.name().equals("primary") && tokenHost.get() == null) {
                throw new UnresolvableProviderHostException(
                        "Provider 'primary token endpoint' base URL host could not be resolved: login.example.test",
                        new UnknownHostException("login.example.test"));
            }
            return upstream;
        };
        RoutingPolicyRepository repository = new RoutingPolicyRepository(
                Files.writeString(tempDir.resolve("routing.yaml"), ONE_PROVIDER), buildsOnlyWhenTheTokenHostResolves, options());
        ProviderAdapter primary = repository.adapterFor("primary").orElseThrow();

        assertThat(primary.providerName()).isEqualTo("primary");
        assertThat(errorOf(primary.invoke(chat())).errorCode()).isEqualTo("provider_unreachable");
        assertThat(warnings).singleElement().asString().contains("login.example.test");
        assertThat(repository.providerProblems()).singleElement()
                .satisfies(problem -> assertThat(problem.kind()).isEqualTo(ProviderProblem.Kind.ADDRESS_UNVERIFIED));

        tokenHost.set("resolves now");
        later(Duration.ofSeconds(6));

        assertThat(errorOf(primary.invoke(chat())).message()).isEqualTo("reached upstream");
        assertThat(repository.providerProblems()).isEmpty();
    }

    /**
     * The limits on a provider's calls are part of what it is built
     * with. A provider that is built later, once its token endpoint
     * resolves, is built with the limits it would have had at startup:
     * the global ones with its own {@code timeouts:} block applied.
     */
    @Test
    void aProviderBuiltLaterIsBuiltWithTheLimitsItWouldHaveHadAtStartup() throws IOException {
        dns.put("models.example.test", new String[] {PUBLIC});
        AtomicReference<String> tokenHost = new AtomicReference<>();
        List<UpstreamTimeouts> builtWith = new ArrayList<>();
        ProviderAdapterFactory buildsOnlyWhenTheTokenHostResolves = (provider, context) -> {
            if (!provider.name().equals("primary")) {
                return Optional.empty();
            }
            if (tokenHost.get() == null) {
                throw new UnresolvableProviderHostException(
                        "Provider 'primary token endpoint' base URL host could not be resolved: login.example.test",
                        new UnknownHostException("login.example.test"));
            }
            builtWith.add(context.timeouts());
            return Optional.of(upstream);
        };
        UpstreamTimeouts global = UpstreamTimeouts.DEFAULTS.with(TimeoutOverrides.of(Map.of(UpstreamLimit.STREAM_IDLE, Duration.ofSeconds(20))));
        ProviderAdapterResolver resolver = new ProviderAdapterResolver(List.of(buildsOnlyWhenTheTokenHostResolves),
                (provider, context) -> Optional.of(new Upstream()),
                new ProviderAdapterContext(Map.of(), Path.of("/nonexistent-home"), Clock.systemUTC(), (description, url) -> { }).withTimeouts(global),
                reference -> Optional.empty());
        RoutingPolicyRepository repository = new RoutingPolicyRepository(Files.writeString(tempDir.resolve("routing.yaml"), """
                providers:
                  primary:
                    type: ollama
                    baseUrl: https://models.example.test
                    timeouts: { connect: 1s, response: 40s }
                routes: []
                """), resolver, options());
        ProviderAdapter primary = repository.adapterFor("primary").orElseThrow();
        assertThat(errorOf(primary.invoke(chat())).errorCode()).isEqualTo("provider_unreachable");
        assertThat(builtWith).isEmpty();

        tokenHost.set("resolves now");
        later(Duration.ofSeconds(6));
        primary.invoke(chat());

        assertThat(builtWith).containsExactly(new UpstreamTimeouts(Duration.ofSeconds(1), Duration.ofSeconds(40),
                UpstreamTimeouts.DEFAULTS.firstChunk(), Duration.ofSeconds(20), UpstreamTimeouts.DEFAULTS.request(),
                UpstreamTimeouts.DEFAULTS.batchTransfer()));
        assertThat(upstream.calls).hasValue(1);
    }

    @Test
    void anExplicitReloadStaysStrictAboutATokenEndpointThatDoesNotResolve() throws IOException {
        dns.put("models.example.test", new String[] {PUBLIC});
        AtomicReference<Boolean> tokenHostResolves = new AtomicReference<>(true);
        RoutingPolicyRepository repository = new RoutingPolicyRepository(
                Files.writeString(tempDir.resolve("routing.yaml"), ONE_PROVIDER), cfg -> {
                    if (!tokenHostResolves.get()) {
                        throw new UnresolvableProviderHostException("token host could not be resolved", new UnknownHostException("x"));
                    }
                    return upstream;
                }, options());

        tokenHostResolves.set(false);

        assertThatThrownBy(repository::reload).isInstanceOf(UnresolvableProviderHostException.class);
    }

    @Test
    void aSlowLookupHoldsUpOnlyTheCallThatMakesItNotEveryCallToTheProvider() throws Exception {
        dns.put("models.example.test", new String[] {PUBLIC});
        ProviderAdapter primary = load(ONE_PROVIDER).adapterFor("primary").orElseThrow();
        later(Duration.ofSeconds(31));
        CountDownLatch release = new CountDownLatch(1);
        slowLookup.set(release);

        CompletableFuture<ProviderResponse> rechecking = CompletableFuture.supplyAsync(() -> primary.invoke(chat()));
        assertThat(slowLookupStarted.await(5, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<ProviderResponse> meanwhile = CompletableFuture.supplyAsync(() -> primary.invoke(chat()));

        assertThat(errorOf(meanwhile.get(2, TimeUnit.SECONDS)).message()).isEqualTo("reached upstream");
        assertThat(rechecking).isNotDone();

        release.countDown();
        assertThat(errorOf(rechecking.get(5, TimeUnit.SECONDS)).message()).isEqualTo("reached upstream");
    }

    @Test
    void aSlowLookupDoesNotLetACallThroughToAHostThatWasNeverVerified() throws Exception {
        ProviderAdapter primary = load(ONE_PROVIDER).adapterFor("primary").orElseThrow();
        later(Duration.ofSeconds(6));
        CountDownLatch release = new CountDownLatch(1);
        slowLookup.set(release);

        CompletableFuture<ProviderResponse> rechecking = CompletableFuture.supplyAsync(() -> primary.invoke(chat()));
        assertThat(slowLookupStarted.await(5, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<ProviderResponse> meanwhile = CompletableFuture.supplyAsync(() -> primary.invoke(chat()));

        assertThat(errorOf(meanwhile.get(2, TimeUnit.SECONDS)).errorCode()).isEqualTo("provider_unreachable");
        release.countDown();
        rechecking.get(5, TimeUnit.SECONDS);
        assertThat(upstream.calls).hasValue(0);
    }

    @Test
    void aTokenEndpointThatTurnsOutToBeOnAPrivateAddressIsRefusedWithOneWarning() throws IOException {
        dns.put("models.example.test", new String[] {PUBLIC});
        AtomicReference<RuntimeException> failure = new AtomicReference<>(new UnresolvableProviderHostException(
                "Provider 'primary token endpoint' base URL host could not be resolved: login.example.test",
                new UnknownHostException("login.example.test")));
        RoutingPolicyRepository repository = new RoutingPolicyRepository(
                Files.writeString(tempDir.resolve("routing.yaml"), ONE_PROVIDER), cfg -> {
                    if (cfg.name().equals("primary")) {
                        throw failure.get();
                    }
                    return new Upstream();
                }, options());
        ProviderAdapter primary = repository.adapterFor("primary").orElseThrow();

        failure.set(new SsrfProtectionException(
                "Provider 'primary token endpoint' base URL resolves to a private/reserved address (" + PRIVATE + "), rejected per F9.3"));
        later(Duration.ofSeconds(6));

        assertThat(errorOf(primary.invoke(chat()))).satisfies(error -> {
            assertThat(error.errorCode()).isEqualTo("provider_unreachable");
            assertThat(error.message()).contains(PRIVATE);
        });
        assertThat(repository.providerProblems()).singleElement().satisfies(problem -> {
            assertThat(problem.kind()).isEqualTo(ProviderProblem.Kind.ADDRESS_REFUSED);
            assertThat(problem.detail()).contains(PRIVATE);
        });

        later(Duration.ofSeconds(6));
        primary.invoke(chat());

        assertThat(warnings).hasSize(2);
        assertThat(warnings.get(1)).contains(PRIVATE).contains("provider_unreachable");
    }

    @Test
    void aProviderThatStillCannotBeBuiltForAnotherReasonFailsTheCallAsUnreachableNotTheRequest() throws IOException {
        dns.put("models.example.test", new String[] {PUBLIC});
        AtomicReference<RuntimeException> failure = new AtomicReference<>(new UnresolvableProviderHostException(
                "Provider 'primary token endpoint' base URL host could not be resolved: login.example.test",
                new UnknownHostException("login.example.test")));
        RoutingPolicyRepository repository = new RoutingPolicyRepository(
                Files.writeString(tempDir.resolve("routing.yaml"), ONE_PROVIDER), cfg -> {
                    if (cfg.name().equals("primary")) {
                        throw failure.get();
                    }
                    return new Upstream();
                }, options());
        ProviderAdapter primary = repository.adapterFor("primary").orElseThrow();

        failure.set(new IllegalStateException());
        later(Duration.ofSeconds(6));

        assertThat(errorOf(primary.invoke(chat())).errorCode()).isEqualTo("provider_unreachable");
        assertThat(repository.providerProblems()).singleElement()
                .satisfies(problem -> assertThat(problem.provider()).isEqualTo("primary"));
        later(Duration.ofSeconds(6));
        assertThat(errorOf(primary.invoke(chat())).errorCode()).isEqualTo("provider_unreachable");
        assertThat(warnings).hasSize(2);
    }

    @Test
    void aTestCanLoadTheFileWithoutLookingUpAnyHost() throws IOException {
        RoutingPolicyRepository repository = load("""
                providers:
                  hosted:
                    type: openai-compatible
                    baseUrl: https://no-such-host.invalid/v1
                routes:
                  - alias: chat
                    chain:
                      - provider: hosted
                        model: some-model
                """, RoutingLoadOptions.defaults().reportingWarningsTo(warnings::add).withoutResolvingHosts());

        assertThat(repository.adapterFor("hosted")).isPresent();
        assertThat(warnings).noneMatch(warning -> warning.contains("no-such-host.invalid"));
    }

    @Test
    void anAddressWrittenInTheFileIsStillCheckedWhenNoHostIsLookedUp() {
        assertThatThrownBy(() -> load("""
                providers:
                  internal:
                    type: openai-compatible
                    baseUrl: http://10.0.0.5/v1
                routes:
                  - alias: chat
                    chain:
                      - provider: internal
                        model: some-model
                """, RoutingLoadOptions.defaults().withoutResolvingHosts()))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("10.0.0.5");
    }
}
