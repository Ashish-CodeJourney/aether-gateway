package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.credentials.CredentialStorageDisabledException;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.ProviderAdapterFactory;
import com.aether.gateway.router.credentials.CredentialsMissingProviderAdapter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Flow;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Issue #198: which providers in a routing file have no credentials to
 * call with, for every way a provider type authenticates. The reason
 * names the variable or stored credential and the routing.yaml setting
 * that points at it, and never a value.
 */
class ProviderCredentialCheckTest {

    private record Built(String providerName, String apiKey) implements ProviderAdapter {

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            return new ProviderResponse.ProviderError("stub", "called with key " + apiKey, 500, false);
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }
    }

    private final List<String> built = new ArrayList<>();
    private final ProviderAdapterFactory everyType = (provider, context) -> {
        built.add(provider.name());
        return Optional.of(new Built(provider.name(), context.apiKey()));
    };

    private ProviderAdapterResolver resolver(Map<String, String> environment) {
        return resolver(environment, name -> Optional.empty());
    }

    private ProviderAdapterResolver resolver(Map<String, String> environment, Function<String, Optional<String>> storedCredentials) {
        return new ProviderAdapterResolver(List.of(), everyType,
                new ProviderAdapterContext(environment, Path.of("/nonexistent-home"), Clock.systemUTC(), (description, url) -> { }),
                storedCredentials);
    }

    private static ProviderConfig provider(String settings) {
        String yaml = "providers:\n  p:\n" + settings.indent(4) + "routes: []\n";
        return new RoutingYamlParser().parse(yaml).providers().get("p");
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "anthropic", "gemini", "ollama", "openai-compatible", "in-house-type"})
    void aProviderNamingAKeyVariableThatIsNotSetHasNoCredentials(String type) {
        ProviderConfig provider = provider("type: " + type + "\nbaseUrl: https://8.8.8.8\napiKeyEnvVar: MY_KEY");

        assertThat(resolver(Map.of()).missingCredentials(provider))
                .contains("environment variable MY_KEY (apiKeyEnvVar) is not set");
        assertThat(resolver(Map.of("MY_KEY", "   ")).missingCredentials(provider))
                .contains("environment variable MY_KEY (apiKeyEnvVar) is not set");
        assertThat(resolver(Map.of("MY_KEY", "sk-secret")).missingCredentials(provider)).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({
            "openrouter, OPENROUTER_API_KEY", "mistral, MISTRAL_API_KEY", "deepseek, DEEPSEEK_API_KEY", "xai, XAI_API_KEY",
            "together, TOGETHER_API_KEY", "groq, GROQ_API_KEY", "cohere, COHERE_API_KEY"})
    void aPresetIsCheckedAgainstTheKeyVariableItDefaultsTo(String type, String defaultVariable) {
        ProviderConfig provider = provider("type: " + type);

        assertThat(resolver(Map.of()).missingCredentials(provider))
                .contains("environment variable " + defaultVariable + " (apiKeyEnvVar) is not set");
        assertThat(resolver(Map.of(defaultVariable, "sk-secret")).missingCredentials(provider)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"openai", "anthropic", "gemini", "ollama", "openai-compatible"})
    void aProviderThatNamesNoKeyVariableIsNotReported(String type) {
        ProviderConfig provider = provider("type: " + type + "\nbaseUrl: https://8.8.8.8");

        assertThat(resolver(Map.of()).missingCredentials(provider)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"type: mock\nbaseUrl: https://8.8.8.8\napiKeyEnvVar: MY_KEY", "type: echo\napiKeyEnvVar: MY_KEY"})
    void aTypeThatNeverSendsAKeyIsNotReportedWhateverItNames(String settings) {
        assertThat(resolver(Map.of()).missingCredentials(provider(settings))).isEmpty();
    }

    @Test
    void aStoredCredentialThatDoesNotExistIsReportedByItsName() {
        ProviderConfig provider = provider("type: openai\ncredentialsRef: team-key");

        assertThat(resolver(Map.of()).missingCredentials(provider))
                .contains("stored credential 'team-key' (credentialsRef) does not exist");
        assertThat(resolver(Map.of(), name -> Optional.of("sk-stored")).missingCredentials(provider)).isEmpty();
    }

    @Test
    void aStoredCredentialThatCannotBeReadIsReportedWithTheReason() {
        ProviderConfig provider = provider("type: openai\ncredentialsRef: team-key");
        Function<String, Optional<String>> storageDisabled = name -> {
            throw new CredentialStorageDisabledException();
        };

        assertThat(resolver(Map.of(), storageDisabled).missingCredentials(provider)).hasValueSatisfying(reason -> assertThat(reason)
                .startsWith("stored credential 'team-key' (credentialsRef) cannot be read: ")
                .contains("AETHER_CREDENTIALS_MASTER_KEY"));
    }

    @Test
    void anAzureProviderIsCheckedForTheCredentialsOfItsMode() {
        ProviderConfig apiKey = provider("type: azure-openai\nresource: contoso");
        ProviderConfig clientSecret = provider("type: azure-openai\nresource: contoso\ncredentials: client-secret");
        ProviderConfig managedIdentity = provider("type: azure-openai\nresource: contoso\ncredentials: managed-identity");

        assertThat(resolver(Map.of()).missingCredentials(apiKey))
                .contains("environment variable AZURE_OPENAI_API_KEY (apiKeyEnvVar) is not set");
        assertThat(resolver(Map.of("AZURE_TENANT_ID", "tenant")).missingCredentials(clientSecret))
                .contains("environment variables AZURE_CLIENT_ID (clientIdEnvVar) and AZURE_CLIENT_SECRET (clientSecretEnvVar) are not set");
        assertThat(resolver(Map.of("AZURE_TENANT_ID", "t", "AZURE_CLIENT_ID", "c", "AZURE_CLIENT_SECRET", "s")).missingCredentials(clientSecret))
                .isEmpty();
        assertThat(resolver(Map.of()).missingCredentials(managedIdentity)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"bedrock", "bedrock-converse"})
    void aBedrockProviderWithStaticCredentialsNeedsItsKeyIdAndSecretButNotASessionToken(String type) {
        ProviderConfig staticKeys = provider("type: " + type + "\nregion: us-east-1");
        ProviderConfig defaultChain = provider("type: " + type + "\nregion: us-east-1\ncredentials: default");

        assertThat(resolver(Map.of("AWS_ACCESS_KEY_ID", "AKID")).missingCredentials(staticKeys))
                .contains("environment variable AWS_SECRET_ACCESS_KEY (awsSecretAccessKeyEnvVar) is not set");
        assertThat(resolver(Map.of()).missingCredentials(staticKeys)).contains("environment variables AWS_ACCESS_KEY_ID "
                + "(awsAccessKeyIdEnvVar) and AWS_SECRET_ACCESS_KEY (awsSecretAccessKeyEnvVar) are not set");
        assertThat(resolver(Map.of("AWS_ACCESS_KEY_ID", "AKID", "AWS_SECRET_ACCESS_KEY", "secret")).missingCredentials(staticKeys)).isEmpty();
        assertThat(resolver(Map.of()).missingCredentials(defaultChain)).isEmpty();
    }

    @Test
    void aVertexProviderWithStaticCredentialsNeedsAServiceAccountVariableThatIsSet() {
        ProviderConfig unnamed = provider("type: vertex\nregion: us-central1\nproject: p1");
        ProviderConfig named = provider("type: vertex\nregion: us-central1\nproject: p1\nserviceAccountEnvVar: MY_SERVICE_ACCOUNT");
        ProviderConfig defaultChain = provider("type: vertex\nregion: us-central1\nproject: p1\ncredentials: default");

        assertThat(resolver(Map.of()).missingCredentials(unnamed))
                .contains("no service account is configured: set serviceAccountEnvVar, or credentials: default");
        assertThat(resolver(Map.of()).missingCredentials(named))
                .contains("environment variable MY_SERVICE_ACCOUNT (serviceAccountEnvVar) is not set");
        assertThat(resolver(Map.of("MY_SERVICE_ACCOUNT", "{}")).missingCredentials(named)).isEmpty();
        assertThat(resolver(Map.of()).missingCredentials(defaultChain)).isEmpty();
    }

    @Test
    void theReasonNeverCarriesAValueFromTheEnvironment() {
        ProviderConfig clientSecret = provider("type: azure-openai\nresource: contoso\ncredentials: client-secret");
        Map<String, String> environment = Map.of("AZURE_TENANT_ID", "tenant-value-7c1e", "AZURE_CLIENT_ID", "client-value-99ab");

        assertThat(resolver(environment).missingCredentials(clientSecret).orElseThrow())
                .doesNotContain("tenant-value-7c1e", "client-value-99ab");
    }

    @Test
    void aProviderWithNoCredentialsAnswersEveryCallWithoutGoingUpstream() {
        ProviderConfig provider = provider("type: openai\napiKeyEnvVar: MY_KEY");

        ProviderAdapter adapter = resolver(Map.of()).apply(provider);

        assertThat(adapter).isInstanceOf(CredentialsMissingProviderAdapter.class);
        assertThat(adapter.providerName()).isEqualTo("p");
        assertThat(adapter.invoke(chat())).isInstanceOfSatisfying(ProviderResponse.ProviderError.class, error -> {
            assertThat(error.errorCode()).isEqualTo("provider_credentials_missing");
            assertThat(error.httpStatus()).isEqualTo(401);
            assertThat(error.message()).isEqualTo("No credentials configured for provider 'p'");
        });
    }

    @Test
    void aTypeNoFactoryKnowsIsStillRefusedWhenItsKeyVariableIsNotSet() {
        ProviderAdapterResolver nothingRecognised = new ProviderAdapterResolver(List.of(), (provider, context) -> Optional.empty(),
                new ProviderAdapterContext(Map.of(), Path.of("/nonexistent-home"), Clock.systemUTC(), (description, url) -> { }),
                name -> Optional.empty());

        assertThatThrownBy(() -> nothingRecognised.apply(provider("type: opnai\nbaseUrl: https://8.8.8.8\napiKeyEnvVar: MY_KEY")))
                .isInstanceOf(UnknownProviderTypeException.class)
                .hasMessageContaining("Provider 'p' has unknown type 'opnai'");
    }

    @Test
    void whatACallerIsToldDoesNotNameTheVariable() {
        ProviderAdapter adapter = resolver(Map.of()).apply(provider("type: openai\napiKeyEnvVar: MY_KEY"));

        assertThat(((ProviderResponse.ProviderError) adapter.invoke(chat())).message()).doesNotContain("MY_KEY");
    }

    @Test
    void aCallerBringingItsOwnKeyStillReachesAProviderWhoseOwnKeyIsMissing() {
        ProviderConfig provider = provider("type: openai\napiKeyEnvVar: MY_KEY");

        ProviderAdapter adapter = resolver(Map.of()).withApiKey(provider, "sk-callers-own");

        assertThat(adapter).isEqualTo(new Built("p", "sk-callers-own"));
    }

    @Test
    void aProviderWhoseStoredCredentialDoesNotExistIsPassedOverNotFailedWithAnException() {
        ProviderConfig provider = provider("type: openai\ncredentialsRef: team-key");

        ProviderAdapter adapter = resolver(Map.of()).apply(provider);

        assertThat(adapter.invoke(chat())).isInstanceOfSatisfying(ProviderResponse.ProviderError.class,
                error -> assertThat(error.errorCode()).isEqualTo("provider_credentials_missing"));
        assertThat(built).isEmpty();
    }

    @Test
    void aStoredCredentialCreatedAfterStartupIsUsedOnTheNextCall() {
        ProviderConfig provider = provider("type: openai\ncredentialsRef: team-key");
        List<String> stored = new ArrayList<>();
        ProviderAdapter adapter = resolver(Map.of(), name -> stored.stream().findFirst()).apply(provider);

        ProviderResponse before = adapter.invoke(chat());
        stored.add("sk-created-later");
        ProviderResponse after = adapter.invoke(chat());

        assertThat(((ProviderResponse.ProviderError) before).errorCode()).isEqualTo("provider_credentials_missing");
        assertThat(((ProviderResponse.ProviderError) after).message()).isEqualTo("called with key sk-created-later");
    }

    private static ChatCompletionRequest chat() {
        return new ChatCompletionRequest("m1", List.of(new ChatMessage("user", "hello")), false);
    }
}
