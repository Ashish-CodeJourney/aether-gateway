package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.domain.provider.ProviderDefinition;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProviderAdapterResolverTest {

    private record Built(String factory, String providerName, String type, String baseUrl, String apiKey) implements ProviderAdapter {

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return new ProviderResponse.ProviderError("stub", "built by " + factory + " with key " + apiKey, 500, false);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    private static ProviderAdapterFactory accepting(String factoryName, String... types) {
        return (provider, context) -> List.of(types).contains(provider.type())
                ? Optional.of(new Built(factoryName, provider.name(), provider.type(), provider.baseUrl(), context.apiKey()))
                : Optional.empty();
    }

    private static final ProviderAdapterFactory BUILT_IN = accepting("built-in", "mock", "openai", "gemini");
    private static final Function<String, Optional<String>> NO_STORED_CREDENTIALS = name -> Optional.empty();

    private static ProviderAdapterContext context(Map<String, String> environment) {
        return new ProviderAdapterContext(environment, Path.of("/nonexistent-home"), Clock.systemUTC(), (description, url) -> { });
    }

    private static ProviderAdapterResolver resolver(Map<String, String> environment, ProviderAdapterFactory... custom) {
        return new ProviderAdapterResolver(List.of(custom), BUILT_IN, context(environment), NO_STORED_CREDENTIALS);
    }

    private static ProviderConfig provider(String type) {
        return new ProviderConfig("p", "https://8.8.8.8", type, "MY_KEY");
    }

    @Test
    void theBuiltInFactoryBuildsATypeNoCustomFactoryTakes() {
        ProviderAdapter adapter = resolver(Map.of(), accepting("custom", "fake-test")).apply(provider("openai"));

        assertThat(adapter).isEqualTo(new Built("built-in", "p", "openai", "https://8.8.8.8", null));
    }

    @Test
    void aCustomFactoryBuildsATypeTheBuiltInOneDoesNotKnow() {
        ProviderAdapter adapter = resolver(Map.of(), accepting("custom", "fake-test")).apply(provider("fake-test"));

        assertThat(adapter).isEqualTo(new Built("custom", "p", "fake-test", "https://8.8.8.8", null));
    }

    @Test
    void customFactoriesAreAskedInOrderAndBeforeTheBuiltInOne() {
        ProviderAdapterResolver resolver = resolver(Map.of(),
                accepting("first", "fake-test"), accepting("second", "fake-test", "openai"));

        assertThat(resolver.apply(provider("fake-test"))).extracting("factory").isEqualTo("first");
        assertThat(resolver.apply(provider("openai"))).extracting("factory").isEqualTo("second");
    }

    @Test
    void theApiKeyComesFromTheEnvironmentVariableTheProviderNames() {
        assertThat(resolver(Map.of("MY_KEY", "sk-env", "OTHER_KEY", "sk-other")).apply(provider("openai")))
                .extracting("apiKey").isEqualTo("sk-env");
    }

    @Test
    void aProviderWhoseKeyVariableIsUnsetBlankOrUnnamedHasNoApiKey() {
        assertThat(resolver(Map.of()).apply(provider("openai"))).extracting("apiKey").isNull();
        assertThat(resolver(Map.of("MY_KEY", "  ")).apply(provider("openai"))).extracting("apiKey").isNull();
        assertThat(resolver(Map.of("MY_KEY", "sk-env")).apply(new ProviderConfig("p", "https://8.8.8.8", "openai", null)))
                .extracting("apiKey").isNull();
    }

    @Test
    void theGatewayStillHandsABlankKeyVariableToTheAdapterUnchanged() {
        ProviderAdapterResolver asTheGatewayAlwaysHas = resolver(Map.of("MY_KEY", "  ")).passingBlankApiKeysThrough();

        assertThat(asTheGatewayAlwaysHas.apply(provider("gemini"))).extracting("apiKey").isEqualTo("  ");
        assertThat(resolver(Map.of()).passingBlankApiKeysThrough().apply(provider("gemini"))).extracting("apiKey").isNull();
    }

    @Test
    void aProviderNamingAStoredCredentialIsBuiltWithThatCredentialAndRebuiltWhenItRotates() {
        var stored = new AtomicReference<>("sk-stored-one");
        ProviderAdapterResolver resolver = new ProviderAdapterResolver(List.of(), BUILT_IN, context(Map.of("MY_KEY", "sk-env")),
                name -> "team-key".equals(name) ? Optional.of(stored.get()) : Optional.empty());
        ProviderAdapter adapter = resolver.apply(new ProviderConfig("p", "https://8.8.8.8", "openai", null, CloudSettings.NONE, "team-key"));

        String first = messageOf(adapter.invoke(chat()));
        stored.set("sk-stored-two");
        String second = messageOf(adapter.invoke(chat()));

        assertThat(adapter.providerName()).isEqualTo("p");
        assertThat(first).isEqualTo("built by built-in with key sk-stored-one");
        assertThat(second).isEqualTo("built by built-in with key sk-stored-two");
    }

    @Test
    void aCallerCanBuildTheSameProviderWithAnotherKey() {
        ProviderAdapter adapter = resolver(Map.of("MY_KEY", "sk-env"), accepting("custom", "fake-test"))
                .withApiKey(provider("fake-test"), "sk-callers-own");

        assertThat(adapter).isEqualTo(new Built("custom", "p", "fake-test", "https://8.8.8.8", "sk-callers-own"));
    }

    @Test
    void aTypeNoFactoryRecognisesIsRefusedNamingTheTypesThatExist() {
        ProviderAdapterResolver resolver = resolver(Map.of(), accepting("custom", "fake-test"));

        assertThatThrownBy(() -> resolver.apply(new ProviderConfig("in-process", null, "fake-tset", null)))
                .isInstanceOf(UnknownProviderTypeException.class)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Provider 'in-process' has unknown type 'fake-tset'")
                .hasMessageContaining("anthropic, azure-openai, bedrock")
                .hasMessageContaining("ProviderAdapterFactory");
    }

    @Test
    void aBaseUrlDoesNotTurnAnUnrecognisedTypeIntoTheMockType() {
        ProviderAdapterResolver resolver = resolver(Map.of("MY_KEY", "sk-env"));

        assertThatThrownBy(() -> resolver.apply(provider("antropic")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Provider 'p' has unknown type 'antropic'")
                .hasMessageContaining("mock");
    }

    @Test
    void mockStaysATypeARoutingFileNamesExplicitly() {
        assertThat(resolver(Map.of()).apply(provider("mock")))
                .isEqualTo(new Built("built-in", "p", "mock", "https://8.8.8.8", null));
    }

    @Test
    void factoriesReadEverythingElseThroughTheContextTheResolverWasGiven() {
        List<ProviderAdapterContext> seen = new ArrayList<>();
        ProviderAdapterFactory recording = (provider, context) -> {
            seen.add(context);
            return Optional.empty();
        };

        resolver(Map.of("REGION_HINT", "eu"), recording).apply(provider("openai"));

        assertThat(seen).singleElement().satisfies(context -> {
            assertThat(context.environmentVariable("REGION_HINT")).contains("eu");
            assertThat(context.userHome()).isEqualTo(Path.of("/nonexistent-home"));
        });
    }

    @Test
    void theSystemContextRefusesATokenEndpointOnAPrivateAddress() {
        ProviderAdapterContext system = ProviderAdapterResolver.systemContext();

        assertThat(system.environment()).isEqualTo(System.getenv());
        assertThatThrownBy(() -> system.endpoints().validate("p token endpoint", "https://127.0.0.1/token"))
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("p token endpoint");
    }

    @Test
    void aParsedProviderIsTheDefinitionAFactoryReads() {
        ProviderConfig parsed = new RoutingYamlParser().parse("""
                providers:
                  claude-on-vertex:
                    type: vertex
                    region: us-central1
                    project: p1
                    credentials: default
                  azure:
                    type: azure-openai
                    resource: my-resource
                    apiVersion: 2024-10-21
                routes: []
                """).providers().get("claude-on-vertex");
        ProviderDefinition definition = parsed;

        assertThat(definition.name()).isEqualTo("claude-on-vertex");
        assertThat(definition.type()).isEqualTo("vertex");
        assertThat(definition.cloud().project()).isEqualTo("p1");
        assertThat(definition.cloud().usesDefaultChain()).isTrue();
        assertThat(definition.azure().deployments()).isEmpty();
    }

    private static String messageOf(ProviderResponse response) {
        return ((ProviderResponse.ProviderError) response).message();
    }

    private static ChatCompletionRequest chat() {
        return new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false);
    }

    @Test
    void everyFactoryCustomOrBuiltInIsHandedTheLimitsResolvedForTheProvider() {
        java.util.List<com.aether.gateway.core.domain.timeout.UpstreamTimeouts> seen = new ArrayList<>();
        ProviderAdapterFactory custom = (provider, context) -> {
            seen.add(context.timeouts());
            return Optional.of(new Built("custom", provider.name(), provider.type(), provider.baseUrl(), context.apiKey()));
        };
        var global = com.aether.gateway.core.domain.timeout.UpstreamTimeouts.DEFAULTS.with(
                com.aether.gateway.core.domain.timeout.TimeoutOverrides.of(Map.of(
                        com.aether.gateway.core.domain.timeout.UpstreamLimit.STREAM_IDLE, java.time.Duration.ofSeconds(40))));
        ProviderAdapterResolver resolver = new ProviderAdapterResolver(List.of(custom), BUILT_IN,
                context(Map.of()).withTimeouts(global), NO_STORED_CREDENTIALS);
        ProviderTimeouts providerLimits = new ProviderTimeouts(
                com.aether.gateway.core.domain.timeout.TimeoutOverrides.of(Map.of(
                        com.aether.gateway.core.domain.timeout.UpstreamLimit.CONNECT, java.time.Duration.ofSeconds(2))),
                com.aether.gateway.core.domain.timeout.TimeoutOverrides.of(Map.of(
                        com.aether.gateway.core.domain.timeout.UpstreamLimit.RESPONSE, java.time.Duration.ofMinutes(10))));

        resolver.apply(provider("fake-test").withTimeouts(providerLimits));
        resolver.withApiKey(provider("fake-test").withTimeouts(providerLimits), "sk-byok");
        resolver.apply(provider("fake-test"));

        assertThat(seen.get(0).connect()).isEqualTo(java.time.Duration.ofSeconds(2));
        assertThat(seen.get(0).response()).isEqualTo(java.time.Duration.ofMinutes(10));
        assertThat(seen.get(0).streamIdle()).isEqualTo(java.time.Duration.ofSeconds(40));
        assertThat(seen.get(1)).isEqualTo(seen.get(0));
        assertThat(seen.get(2)).isEqualTo(global);
    }
}
