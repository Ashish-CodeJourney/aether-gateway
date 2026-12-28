package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.ToolCall;
import com.aether.gateway.core.domain.provider.ProviderAdapterContext;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.router.routing.ProviderAdapterResolver;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.cassette.CassetteNotFoundException;
import com.aether.gateway.testkit.cassette.CassetteSession;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.platform.testkit.engine.EngineExecutionResults;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.adapter.JdkFlowAdapter;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static com.aether.gateway.testkit.spring.Engine.failures;
import static com.aether.gateway.testkit.spring.Engine.onlyFailure;
import static org.assertj.core.api.Assertions.assertThat;

/** The providers of the routing file, recorded once with the application's keys and replayed without them. */
@RunsFixtures
class SliceCassetteTest {

    /** Unlike any provider's keys, so that nothing recognises it by its shape. */
    private static final String PROVIDER_KEY = "zebra-crossing-0123456789";
    private static final String OTHER_KEY = "walrus-parade-9876543210";

    @TempDir
    Path cassettes;

    private EngineExecutionResults run(String mode, Class<?> fixture) {
        return Engine.run(Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString()), fixture);
    }

    private String recorded() throws IOException {
        try (Stream<Path> files = Files.walk(cassettes)) {
            return files.filter(Files::isRegularFile).map(file -> {
                try {
                    return Files.readString(file);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }).collect(Collectors.joining("\n"));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TheKeyIsSet {
        @Bean
        ProviderAdapterContext environmentWithTheKey() {
            return ProviderAdapterResolver.systemContext().withEnvironment(Map.of("RECORDING_TEST_LLM", PROVIDER_KEY));
        }
    }

    @Fixture
    @AetherSpringTest
    @AetherCassette("support")
    abstract static class AsksOneQuestion {

        @Test
        void asks(@Autowired SupportApplication.Assistant assistant, AetherTestGateway gateway, CassetteSession cassette) {
            assertThat(assistant.answer("When do you open?")).isEqualTo("At nine.");
            assertThatAether(gateway).usedProvider("hosted").tokenUsage(11, 7);
            assertThat(cassette.name()).isEqualTo("support/asks");
        }
    }

    @SpringBootTest(classes = {SupportApplication.class, TheKeyIsSet.class}, properties = {
            "aether.routing.location=classpath:routing-to-record.yaml", "aether.security.allowed-provider-hosts=localhost"})
    static class WithTheKey extends AsksOneQuestion {

        static final ProviderOnASocket PROVIDER = new ProviderOnASocket(request -> ProviderOnASocket.text("At nine."));

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("RECORDING_TEST_URL", PROVIDER::baseUrl);
        }
    }

    @SpringBootTest(classes = SupportApplication.class, properties = {
            "aether.routing.location=classpath:routing-to-record.yaml", "aether.security.allowed-provider-hosts=localhost"})
    static class WithoutTheKey extends AsksOneQuestion {
    }

    @Test
    void recordsTheProviderTheApplicationWouldCallAndReplaysWithNoKeyAndNoProvider() throws IOException {
        assertThat(onlyFailure(run("replay", WithoutTheKey.class))).isInstanceOf(CassetteNotFoundException.class)
                .hasMessageContaining("-Daether.testkit.mode=record");
        assertThat(failures(run("record", WithTheKey.class))).isEmpty();
        WithTheKey.PROVIDER.close();
        assertThat(WithTheKey.PROVIDER.received()).singleElement()
                .satisfies(request -> assertThat(request.authorization()).isEqualTo("Bearer " + PROVIDER_KEY));

        assertThat(failures(run("replay", WithoutTheKey.class))).isEmpty();
        assertThat(failures(run("replay", WithTheKey.class))).isEmpty();
    }

    @Test
    void recordingWithoutTheKeyWritesNothingAndSaysWhy() throws IOException {
        assertThat(onlyFailure(run("record", NobodyHasTheKey.class)))
                .hasMessageContaining("The cassette was not written: provider \"hosted\" has no credentials on this machine");
        assertThat(recorded()).isEmpty();
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class, properties = {
            "aether.routing.location=classpath:routing-to-record.yaml", "aether.security.allowed-provider-hosts=localhost"})
    @AetherSpringTest
    @AetherCassette
    static class NobodyHasTheKey {
        @Test
        void asks(@Autowired SupportApplication.Assistant assistant) {
            assertThat(assistant.answer("hello")).startsWith("Sorry");
        }
    }

    @Fixture
    @SpringBootTest(classes = {SupportApplication.class, TheKeyIsSet.class}, properties = {
            "aether.routing.location=classpath:routing-to-record.yaml", "aether.security.allowed-provider-hosts=localhost",
            "support.crm.api-key=" + OTHER_KEY})
    @AetherSpringTest
    @AetherCassette
    static class SendsKeysEverywhere {

        static final ProviderOnASocket PROVIDER = new ProviderOnASocket(request -> {
            if (request.contains("\"stream\":true")) {
                return ProviderOnASocket.streamed("your key is zebra-", "crossing-01", "23456789 is it not");
            }
            return request.contains("lookup, please")
                    ? ProviderOnASocket.toolCall("lookup", "{\"key\":\"" + PROVIDER_KEY + "\"}")
                    : ProviderOnASocket.text("the keys are " + PROVIDER_KEY + " and " + OTHER_KEY);
        });

        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("RECORDING_TEST_URL", PROVIDER::baseUrl);
        }

        private static List<ChatMessage> conversation(String question) {
            return List.of(
                    new ChatMessage("system", "Authenticate with " + PROVIDER_KEY),
                    new ChatMessage("user", question + " with " + OTHER_KEY),
                    new ChatMessage("assistant", "", List.of(new ToolCall("call_0", "function", "lookup", "{\"key\":\"" + PROVIDER_KEY + "\"}")), null),
                    new ChatMessage("tool", "{\"used\":\"" + OTHER_KEY + "\"}", List.of(), "call_0"));
        }

        private static ChatCompletionRequest request(String question, boolean stream) {
            return new ChatCompletionRequest("support", conversation(question), stream, null, List.of("""
                    {"type":"function","function":{"name":"lookup","description":"Uses %s","parameters":{"type":"object","properties":{}}}}"""
                    .formatted(PROVIDER_KEY)));
        }

        @Test
        void inPromptsToolsAnswersAndStreams(@Autowired ChatCompletionUseCase chat, @Autowired ChatStreamUseCase streams) {
            assertThat(chat.complete(request("a question", false))).isInstanceOf(ProviderResponse.Completion.class);
            assertThat(chat.complete(request("a lookup, please", false))).isInstanceOf(ProviderResponse.Completion.class);
            assertThat(JdkFlowAdapter.flowPublisherToFlux(streams.stream(request("a stream", true))).collectList().block(Duration.ofSeconds(20)))
                    .isNotEmpty();
        }
    }

    @Test
    void aRecordingHoldsNoKeyWhereverOneTravelled() throws IOException {
        assertThat(failures(run("record", SendsKeysEverywhere.class))).isEmpty();
        SendsKeysEverywhere.PROVIDER.close();

        assertThat(SendsKeysEverywhere.PROVIDER.received()).hasSize(3)
                .allSatisfy(request -> assertThat(request.body()).contains(PROVIDER_KEY, OTHER_KEY));
        assertThat(recorded()).contains("[SECRET_1]", "is it not")
                .doesNotContain(PROVIDER_KEY, OTHER_KEY, "zebra", "crossing", "walrus", "Bearer", "Authorization");
        assertThat(failures(run("replay", SendsKeysEverywhere.class))).isEmpty();
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest
    static class MixesScriptsAndCassettes {
        @Test
        @AetherCassette
        void wantsAMock(@AetherMock("primary") MockLlm primary) {
        }
    }

    @Test
    void aProviderAnswersFromAScriptOrFromACassetteNotBoth() {
        assertThat(failures(run("record", MixesScriptsAndCassettes.class))).singleElement()
                .satisfies(failure -> assertThat(failure).hasMessageContaining("@AetherMock(\"primary\") cannot be used with @AetherCassette"));
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest
    static class WantsACassetteItDoesNotHave {
        @Test
        void wantsIt(CassetteSession cassette) {
        }
    }

    @Test
    void aCassetteParameterNeedsTheAnnotation() {
        assertThat(onlyFailure(run("replay", WantsACassetteItDoesNotHave.class)))
                .hasMessageContaining("A CassetteSession parameter needs @AetherCassette on the test method or its class.");
    }
}
