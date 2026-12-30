package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.CassetteMismatchError;
import com.aether.gateway.testkit.cassette.CassetteNotFoundException;
import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static com.aether.gateway.testkit.spring.Engine.onlyFailure;
import static org.assertj.core.api.Assertions.assertThat;

/** Which settings of an application are secrets, and how a test says otherwise. */
@RunsFixtures
class SettingsThatAreSecretsTest {

    @TempDir
    Path cassettes;

    private List<Throwable> failuresOf(String mode, Class<?> fixture) {
        return failures(Engine.run(settings(mode), fixture));
    }

    private Throwable failureOf(String mode, Class<?> fixture) {
        return onlyFailure(Engine.run(settings(mode), fixture));
    }

    private Map<String, String> settings(String mode) {
        return Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString());
    }

    private String written(String name) throws IOException {
        return Files.readString(cassettes.resolve(name + ".json"));
    }

    private static List<String> secretsIn(String name, String value) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().forEach(source -> environment.getPropertySources().remove(source.getName()));
        environment.getPropertySources().addFirst(new MapPropertySource("test", Map.of(name, value)));
        return Secrets.in(environment).values();
    }

    @ParameterizedTest
    @ValueSource(strings = {"apikey", "api_key", "APIKEY", "secret", "credentials", "passphrase", "private-key", "client-secret", "bearer", "auth", "auth-token",
            "AWS_ACCESS_KEY_ID", "AWS_SECRET_ACCESS_KEY", "connection-string", "sas-token", "PGPASSWORD", "DBPASSWORD", "sslpassword", "keystorePassword",
            "SMTP_PASS", "GITHUB_PAT", "GITHUB_TOKEN", "app.tokens", "app.api-keys[0]", "ENCRYPTION_KEY_BASE64", "OPENAI_KEY_PROD", "openaikey", "jwt",
            "app.accessToken", "x.credential", "app.cert.pem", "SIGNING_PEM", "pem", "signing.key.current", "crm.db-pwd", "connectionString", "db.passwd", "Authorization", "crm.key-2"})
    void aNameWithAWordForACredentialIsASecret(String name) {
        assertThat(secretsIn(name, "a-value-to-keep")).containsExactly("a-value-to-keep");
    }

    @ParameterizedTest
    @ValueSource(strings = {"app.secret-url", "app.password-prefix", "my.token-type", "server.ssl.key-alias", "app.max-tokens", "PWD", "OLDPWD", "tokenizer",
            "spring.kafka.producer.key-serializer", "SSH_AUTH_SOCK", "monkey", "keyboard", "app.author", "compass", "app.path", "tokens-per-minute",
            "server.ssl.key-store", "PASSWORD_STORE_DIR", "app.token-directory", "app.auth-mode", "spring.ssl.bundle.pem.web.truststore.certificate", "app.customer"})
    void aNameThatOnlySoundsLikeOneOrSaysSomethingAboutOneIsNot(String name) {
        assertThat(secretsIn(name, "a-value-to-show")).isEmpty();
    }

    @ParameterizedTest
    @CsvSource(delimiterString = " -> ", value = {
            "jdbc:postgresql://db/x?user=app&password=walrus-parade-9 -> walrus-parade-9",
            "redis://:walrus-parade-9@cache:6379/0 -> walrus-parade-9",
            "amqps://app:walrus%2Fparade-9@queue/v -> walrus%2Fparade-9",
            "amqps://app:walrus%2Fparade-9@queue/v -> walrus/parade-9",
            "mongodb+srv://app:walrus@parade-9@cluster/x -> walrus@parade-9",
            "Server=db;User Id=app;Password=walrus-parade-9;Encrypt=true -> walrus-parade-9",
            "cache:6380,password=walrus-parade-9,ssl=True -> walrus-parade-9",
            "jdbc:oracle:thin:app/walrus-parade-9@db:1521:x -> walrus-parade-9",
            "DefaultEndpointsProtocol=https;AccountName=a;AccountKey=walrus-parade-9== -> walrus-parade-9==",
            "https://blobs/x?sv=2024&sig=walrus-parade-9 -> walrus-parade-9",
            "https://walrus-parade-9@errors.example/1 -> walrus-parade-9",
            "https://walrus%2Fparade-9@github.example/x.git -> walrus/parade-9",
            "https://walrus-parade-9:x-oauth-basic@github.example/x.git -> walrus-parade-9",
            "https://walrus-parade-9:@api.example/v1 -> walrus-parade-9"})
    void aPasswordInsideAnAddressIsASecretWhateverTheSettingIsCalled(String value, String password) {
        assertThat(secretsIn("some.setting", value)).contains(password).doesNotContain(value);
    }

    @Test
    void anAddressWithoutAPasswordHoldsNoSecret() {
        assertThat(secretsIn("some.setting", "https://support.example:8443/path?page=customer&size=1000000")).isEmpty();
        assertThat(secretsIn("some.setting", "https://support.example/@customer/orders")).isEmpty();
        assertThat(secretsIn("some.setting", "postgres://postgres@db/customer")).isEmpty();
        assertThat(secretsIn("some.setting", "https://customer:walrus-parade-9@support.example")).containsExactly("walrus-parade-9");
    }

    static final class Echo implements ChatModel {
        @Override
        public ChatResponse call(Prompt prompt) {
            return new ChatResponse(List.of(new Generation(new AssistantMessage("Dear customer, you said " + prompt.getContents()))));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class EchoingModel {
        @Bean
        ChatModel echo() {
            return new Echo();
        }
    }

    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class})
    @SpringAiCassettes
    abstract static class SaysHello {
        @Test
        @AetherCassette("hello")
        void asks(@Autowired ChatModel model) {
            model.call("hello customer");
        }
    }

    @Fixture
    @TestPropertySource(properties = "cache.key=customer")
    static class WhereTheSettingIsSet extends SaysHello {
    }

    @Fixture
    static class WhereItIsNot extends SaysHello {
    }

    @Test
    void aMismatchNamesTheSettingsWhoseValuesWereMasked() throws IOException {
        assertThat(failuresOf("record", WhereTheSettingIsSet.class)).isEmpty();
        assertThat(written("hello")).contains("hello [SECRET_1]", "\"cache.key\"");
        assertThat(failuresOf("replay", WhereTheSettingIsSet.class)).isEmpty();

        assertThat(failureOf("replay", WhereItIsNot.class)).isInstanceOf(CassetteMismatchError.class)
                .hasMessageContaining("While recording, the values of these settings were masked as secrets: cache.key.")
                .hasMessageContaining("In this run: none.").hasMessageContaining("notSecret");
    }

    @Test
    void aSettingThatIsMaskedOnlyInTheReplayIsNamedInTheMismatch() {
        assertThat(failuresOf("record", WhereItIsNot.class)).isEmpty();

        assertThat(failureOf("replay", WhereTheSettingIsSet.class)).isInstanceOf(CassetteMismatchError.class)
                .hasMessageContaining("masked as secrets: none. In this run: cache.key.");
    }

    @Test
    void aMismatchThatHasNothingToDoWithMaskingDoesNotMentionIt() {
        assertThat(failuresOf("record", WhereItIsNot.class)).isEmpty();

        assertThat(failureOf("replay", SaysGoodbye.class)).message().doesNotContain("masked");
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class})
    @SpringAiCassettes
    static class SaysGoodbye {
        @Test
        @AetherCassette("hello")
        void asks(@Autowired ChatModel model) {
            model.call("goodbye customer");
        }
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class}, properties = {
            "cache.key=customer", "crm.pin=998877665544", "sales.password=kept-anyway"})
    @SpringAiCassettes
    static class SaysWhatIsASecret {
        @Test
        @AetherCassette(value = "chosen", notSecret = "CACHE_KEY", alsoSecret = "crm.pin", alsoSecretValues = "Project Bluebird")
        void asks(@Autowired ChatModel model) {
            assertThat(model.call("customer 998877665544 asks about project bluebird, kept-anyway"))
                    .isEqualTo("Dear customer, you said customer [SECRET_1] asks about [SECRET_2], [SECRET_3]");
        }
    }

    @Test
    void theAnnotationTakesSettingsOutAndPutsSettingsAndValuesIn() throws IOException {
        assertThat(failuresOf("record", SaysWhatIsASecret.class)).isEmpty();
        assertThat(failuresOf("replay", SaysWhatIsASecret.class)).isEmpty();

        assertThat(written("chosen")).contains("\"crm.pin\"", "\"sales.password\"").doesNotContain("cache.key", "998877665544", "luebird");
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class}, properties = "crm.pin=9988")
    @SpringAiCassettes
    static class NamesASecretThatIsTooShort {
        @Test
        @AetherCassette(alsoSecret = "crm.pin")
        void asks(@Autowired ChatModel model) {
            model.call("hello");
        }
    }

    @Test
    void aSecretThatCannotBeMaskedStopsTheRecordingWithoutBeingTold() {
        assertThat(failureOf("record", NamesASecretThatIsTooShort.class)).hasMessageContaining("alsoSecret").hasMessageContaining("crm.pin")
                .hasMessageContaining("6 characters").message().doesNotContain("9988");
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class})
    @SpringAiCassettes
    static class NamesASettingThatIsNotThere {
        @Test
        @AetherCassette(value = "misspelt", alsoSecret = "crm.pni")
        void asks(@Autowired ChatModel model) {
            model.call("hello");
        }
    }

    /** A name with a typing error would leave the secret in the file. */
    @Test
    void aNameThatIsNoSettingStopsTheRecordingAndNotTheReplay() throws IOException {
        assertThat(failureOf("record", NamesASettingThatIsNotThere.class)).hasMessageContaining("alsoSecret").hasMessageContaining("\"crm.pni\"")
                .hasMessageContaining("alsoSecretValues");

        Files.writeString(cassettes.resolve("misspelt.json"), """
                {"version":2,"format":"aether-cassette","interactions":[{"provider":"echo","operation":"chat",
                 "request":{"model":"","messages":[{"role":"user","content":"hello"}]},
                 "response":{"id":"","object":"chat.completion","created":0,"model":"","choices":[
                   {"index":0,"message":{"role":"assistant","content":"fine"},"finishReason":"stop"}]}}]}""");
        assertThat(failuresOf("replay", NamesASettingThatIsNotThere.class)).allSatisfy(failure -> assertThat(failure).hasMessageNotContaining("alsoSecret"));
    }

    @Fixture
    @SpringBootTest(classes = {OrderAssistantApplication.class, EchoingModel.class})
    @SpringAiCassettes
    static class HasACassetteFromBeforeItWasRepeated {
        @ParameterizedTest
        @ValueSource(strings = "red")
        @AetherCassette("colours")
        void asks(String colour, @Autowired ChatModel model) {
            model.call(colour);
        }
    }

    @Test
    void aCassetteWithoutTheInvocationsNumberIsToBeRenamed() throws IOException {
        Files.writeString(cassettes.resolve("colours.json"), "{}");

        assertThat(failureOf("replay", HasACassetteFromBeforeItWasRepeated.class)).isInstanceOf(CassetteNotFoundException.class)
                .hasMessageContaining("No cassette \"colours-1\"").hasMessageContaining("There is a cassette \"colours\"").hasMessageContaining("rename it to \"colours-1\"");
    }
}
