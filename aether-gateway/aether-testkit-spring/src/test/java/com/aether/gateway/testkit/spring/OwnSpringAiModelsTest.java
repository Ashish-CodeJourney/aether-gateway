package com.aether.gateway.testkit.spring;

import com.aether.gateway.testkit.cassette.CassetteMode;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static com.aether.gateway.testkit.spring.Engine.failures;
import static com.aether.gateway.testkit.spring.Engine.onlyFailure;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

/** A Spring AI model of the application's own is not behind the slice, so a context that has one does not start unless the test says it may. */
@RunsFixtures
class OwnSpringAiModelsTest {

    private static final ProviderOnASocket PROVIDER = new ProviderOnASocket(body -> ProviderOnASocket.text("from the provider"));

    @TempDir
    Path cassettes;

    private List<Throwable> failuresOf(String mode, Class<?> fixture) {
        return failures(Engine.run(Map.of("aether.testkit.mode", mode, "aether.testkit.cassettes.dir", cassettes.toString()), fixture));
    }

    private static String everythingSaidBy(Throwable failure) {
        return Stream.iterate(failure, cause -> cause != null, Throwable::getCause).map(Throwable::toString).reduce("", String::concat);
    }

    @SpringBootTest(classes = SupportApplication.class, properties = {"spring.ai.model.chat=openai", "spring.ai.openai.api-key=not-a-real-key"})
    abstract static class WithItsOwnModel {
        @DynamicPropertySource
        static void address(DynamicPropertyRegistry properties) {
            properties.add("spring.ai.openai.base-url", PROVIDER::baseUrl);
        }
    }

    @Fixture
    @AetherSpringTest
    static class AsksItsOwnModel extends WithItsOwnModel {
        @Test
        void asks(@Autowired Map<String, ChatModel> models) {
            models.get("openAiChatModel").call("hi");
        }
    }

    @Fixture
    @AetherSpringTest
    static class RecordsWithItsOwnModel extends WithItsOwnModel {
        @Test
        @AetherCassette(value = "own-model", mode = CassetteMode.RECORD)
        void asks(@Autowired Map<String, ChatModel> models) {
            assertThat(models.get("openAiChatModel").call("hi")).isEqualTo("from the provider");
        }
    }

    @Test
    void aContextWithAModelThatWouldReachItsProviderDoesNotStart() {
        int before = PROVIDER.received().size();

        assertThat(everythingSaidBy(onlyFailure(Engine.run(Map.of("aether.testkit.mode", "replay"), AsksItsOwnModel.class))))
                .contains("openAiChatModel (org.springframework.ai.openai.OpenAiChatModel)", "do not go through Aether", "spring.ai.model.chat=none",
                        "allowOwnSpringAiModels = true", "@SpringAiCassettes");
        assertThat(PROVIDER.received()).hasSize(before);
    }

    @Test
    void aRecordingRunReachesTheProviderPastTheRouterAndKeepsNothingOfIt() throws IOException {
        int before = PROVIDER.received().size();

        assertThat(failures(Engine.run(Map.of("aether.testkit.cassettes.dir", cassettes.toString()), RecordsWithItsOwnModel.class))).isEmpty();

        assertThat(PROVIDER.received()).hasSize(before + 1);
        assertThat(Files.readString(cassettes.resolve("own-model.json"))).contains("\"interactions\": []");
    }

    @Fixture
    @AetherSpringTest
    @TestPropertySource(properties = "spring.ai.model.chat=none")
    static class LeavesItsOwnModelOut extends WithItsOwnModel {
        @Test
        void hasNone(@Autowired ApplicationContext context) {
            assertThat(context.getBeansOfType(ChatModel.class)).isEmpty();
        }
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest(allowOwnSpringAiModels = true)
    static class MocksItsOwnModel {
        @MockitoBean(name = "ownModel")
        ChatModel ownModel;

        @Test
        void asksTheMock() {
            given(ownModel.call("hi")).willReturn("from the mock");

            assertThat(ownModel.call("hi")).isEqualTo("from the mock");
        }
    }

    @Test
    void aTestThatLeavesTheModelOutOrMocksItRuns() {
        assertThat(failuresOf("replay", LeavesItsOwnModelOut.class)).isEmpty();
        assertThat(failuresOf("replay", MocksItsOwnModel.class)).isEmpty();
    }

    static final class OwnEmbeddings implements EmbeddingModel {
        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            throw new AssertionError("never asked");
        }

        @Override
        public float[] embed(Document document) {
            throw new AssertionError("never asked");
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class HasEmbeddings {
        @Bean
        EmbeddingModel ownEmbeddings() {
            return new OwnEmbeddings();
        }
    }

    @Fixture
    @SpringBootTest(classes = SupportApplication.class)
    @AetherSpringTest
    @ContextConfiguration(classes = HasEmbeddings.class)
    static class WithItsOwnEmbeddings {
        @Test
        void neverRuns() {
        }
    }

    @Test
    void anEmbeddingModelCountsToo() {
        assertThat(everythingSaidBy(onlyFailure(Engine.run(Map.of("aether.testkit.mode", "replay"), WithItsOwnEmbeddings.class))))
                .contains("ownEmbeddings (" + OwnEmbeddings.class.getName() + ")", "spring.ai.model.embedding=none");
    }
}
