package com.aether.gateway.starter;

import com.aether.gateway.core.domain.ChatCompletionChoice;
import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatCompletionResponse;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.Usage;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.router.routing.SsrfProtectionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;

/** Issue #170: an application adds a provider type by registering a {@link ProviderAdapterFactory} bean. */
class CustomProviderTypeTest {

    private record FakeAdapter(String providerName, String reply) implements ProviderAdapter {

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return new ProviderResponse.Completion(new ChatCompletionResponse("fake-1", "chat.completion", 1L, request.model(),
                    List.of(new ChatCompletionChoice(0, new ChatMessage("assistant", reply), "stop")), Usage.of(1, 1)));
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    private static ProviderAdapterFactory answering(String type, String reply) {
        return (provider, context) -> type.equals(provider.type())
                ? Optional.of(new FakeAdapter(provider.name(), reply))
                : Optional.empty();
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoFactoriesForTheSameType {

        @Bean
        @Order(2)
        ProviderAdapterFactory askedSecond() {
            return answering("fake-test", "from the second factory");
        }

        @Bean
        @Order(1)
        ProviderAdapterFactory askedFirst() {
            return answering("fake-test", "from the first factory");
        }
    }

    private static final String FAKE_ROUTING = """
            providers:
              fake:
                type: fake-test
                apiKeyEnvVar: FAKE_TEST_KEY
            routes:
              - alias: fake
                chain:
                  - provider: fake
                    model: fake-1
            """;

    private static final ProviderAdapterContext FAKE_KEY_SET =
            ProviderAdapterResolver.systemContext().withEnvironment(Map.of("FAKE_TEST_KEY", "sk-fake"));

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AetherAutoConfiguration.class));

    @TempDir
    Path tempDir;

    @Test
    void aFactoryBeanAddsAProviderTypeAndARequestRoutesToIt() throws IOException {
        runner.withPropertyValues("aether.routing.location=file:" + routing(FAKE_ROUTING))
                .withBean(ProviderAdapterContext.class, () -> FAKE_KEY_SET)
                .withBean(ProviderAdapterFactory.class, () -> answering("fake-test", "answered in-process"))
                .run(context -> {
                    ProviderResponse response = context.getBean(ChatCompletionUseCase.class).complete(chat("fake"));

                    assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
                        assertThat(completion.servedByProvider()).isEqualTo("fake");
                        assertThat(contentOf(completion)).isEqualTo("answered in-process");
                    });
                });
    }

    @Test
    void aCustomTypeNamingAKeyVariableThatIsNotSetIsPassedOverLikeAnyOtherProvider() throws IOException {
        ProviderAdapterContext nothingSet = ProviderAdapterResolver.systemContext().withEnvironment(Map.of());

        runner.withPropertyValues("aether.routing.location=file:" + routing(FAKE_ROUTING))
                .withBean(ProviderAdapterContext.class, () -> nothingSet)
                .withBean(ProviderAdapterFactory.class, () -> answering("fake-test", "answered in-process"))
                .run(context -> assertThat(context.getBean(ChatCompletionUseCase.class).complete(chat("fake")))
                        .isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                                error -> assertThat(error.errorCode()).isEqualTo("provider_credentials_missing")));
    }

    @Test
    void factoryBeansAreAskedInTheirDeclaredOrder() throws IOException {
        runner.withPropertyValues("aether.routing.location=file:" + routing(FAKE_ROUTING))
                .withBean(ProviderAdapterContext.class, () -> FAKE_KEY_SET)
                .withUserConfiguration(TwoFactoriesForTheSameType.class)
                .run(context -> assertThat(contentOf(context.getBean(ChatCompletionUseCase.class).complete(chat("fake"))))
                        .isEqualTo("from the first factory"));
    }

    @Test
    void aFactoryBeanCanTakeOverABuiltInType() {
        runner.withBean(ProviderAdapterFactory.class, () -> answering("echo", "not the built-in echo"))
                .run(context -> assertThat(contentOf(context.getBean(ChatCompletionUseCase.class).complete(chat("echo"))))
                        .isEqualTo("not the built-in echo"));
    }

    @Test
    void builtInTypesStillWorkNextToACustomFactory() {
        runner.withBean(ProviderAdapterFactory.class, () -> answering("fake-test", "answered in-process"))
                .run(context -> assertThat(contentOf(context.getBean(ChatCompletionUseCase.class).complete(chat("echo"))))
                        .startsWith("Echo: "));
    }

    @Test
    void aTypeNoFactoryKnowsStopsTheApplicationNamingTheTypesThatExist() throws IOException {
        runner.withPropertyValues("aether.routing.location=file:" + routing(FAKE_ROUTING))
                .run(context -> assertThat(context).getFailure().rootCause()
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("Provider 'fake' has unknown type 'fake-test'")
                        .hasMessageContaining("openai-compatible"));
    }

    @Test
    void aMistypedBuiltInTypeStopsTheApplicationEvenWhenTheProviderHasABaseUrl() throws IOException {
        String mistyped = """
                providers:
                  claude:
                    type: antropic
                    baseUrl: https://8.8.8.8
                routes: []
                """;

        runner.withPropertyValues("aether.routing.location=file:" + routing(mistyped))
                .run(context -> assertThat(context).getFailure().rootCause()
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("Provider 'claude' has unknown type 'antropic'")
                        .hasMessageContaining("anthropic"));
    }

    @Test
    void aContextBeanReplacesTheRealEnvironmentForEveryFactory() throws IOException {
        ProviderAdapterContext hermetic = ProviderAdapterResolver.systemContext()
                .withEnvironment(Map.of("FAKE_TEST_KEY", "sk-from-the-test", "FAKE_REGION", "eu"))
                .withUserHome(tempDir);
        ProviderAdapterFactory reportingWhatItWasGiven = (provider, context) -> "fake-test".equals(provider.type())
                ? Optional.of(new FakeAdapter(provider.name(),
                        context.apiKey() + " " + context.environmentVariable("FAKE_REGION").orElse("?") + " " + context.userHome()))
                : Optional.empty();

        runner.withPropertyValues("aether.routing.location=file:" + routing(FAKE_ROUTING))
                .withBean(ProviderAdapterContext.class, () -> hermetic)
                .withBean(ProviderAdapterFactory.class, () -> reportingWhatItWasGiven)
                .run(context -> assertThat(contentOf(context.getBean(ChatCompletionUseCase.class).complete(chat("fake"))))
                        .isEqualTo("sk-from-the-test eu " + tempDir));
    }

    @Test
    void aCustomTypeProviderOnAPrivateAddressNeedsItsHostOnTheOperatorAllowList() throws IOException {
        String onLoopback = """
                providers:
                  fake:
                    type: fake-test
                    baseUrl: http://127.0.0.1:9
                routes:
                  - alias: fake
                    chain:
                      - provider: fake
                        model: fake-1
                """;
        var withTheFactory = runner.withPropertyValues("aether.routing.location=file:" + routing(onLoopback))
                .withBean(ProviderAdapterFactory.class, () -> answering("fake-test", "answered on loopback"));

        withTheFactory.run(context -> assertThat(context).getFailure().rootCause()
                .isInstanceOf(SsrfProtectionException.class)
                .hasMessageContaining("aether.security.allowed-provider-hosts"));
        withTheFactory.withPropertyValues("aether.security.allowed-provider-hosts=127.0.0.1")
                .run(context -> assertThat(contentOf(context.getBean(ChatCompletionUseCase.class).complete(chat("fake"))))
                        .isEqualTo("answered on loopback"));
    }

    @Test
    void theOperatorAllowListCoversProviderBaseUrlsButNeverATokenEndpoint() throws IOException {
        String azureOnAnAllowListedHost = """
                providers:
                  azure:
                    type: azure-openai
                    endpoint: https://127.0.0.1
                    credentials: client-secret
                routes: []
                """;
        ProviderAdapterContext tokenEndpointOnTheSameHost = ProviderAdapterResolver.systemContext().withEnvironment(Map.of(
                "AZURE_TENANT_ID", "tenant", "AZURE_CLIENT_ID", "client", "AZURE_CLIENT_SECRET", "secret",
                "AZURE_AUTHORITY_HOST", "https://127.0.0.1", "AETHER_AZURE_TOKEN_HOSTS", "127.0.0.1"));

        runner.withPropertyValues("aether.routing.location=file:" + routing(azureOnAnAllowListedHost),
                        "aether.security.allowed-provider-hosts=127.0.0.1")
                .withBean(ProviderAdapterContext.class, () -> tokenEndpointOnTheSameHost)
                .run(context -> assertThat(context).getFailure().rootCause()
                        .isInstanceOf(SsrfProtectionException.class)
                        .hasMessageContaining("azure token endpoint"));
    }

    private Path routing(String yaml) throws IOException {
        return Files.writeString(tempDir.resolve("routing.yaml"), yaml);
    }

    private static String contentOf(ProviderResponse response) {
        assertThat(response).isInstanceOf(ProviderResponse.Completion.class);
        return ((ProviderResponse.Completion) response).response().choices().getFirst().message().content();
    }

    private static ChatCompletionRequest chat(String model) {
        return new ChatCompletionRequest(model, List.of(new ChatMessage("user", "hello")), false);
    }
}
