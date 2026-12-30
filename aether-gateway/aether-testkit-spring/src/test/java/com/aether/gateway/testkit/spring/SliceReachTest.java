package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.starter.AetherRouter;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.json.JsonTest;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ContextConfiguration;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

/** Where the slice reaches besides an application that injects a use case from a whole context. */
class SliceReachTest {

    @Nested
    @JsonTest
    @ContextConfiguration(classes = SupportApplication.class)
    @AetherSpringTest
    class ATestSliceOfSpringBootsOwn {
        @Test
        void getsTheStartersBeansToo(@Autowired SupportApplication.Assistant assistant, @AetherMock("primary") MockLlm primary) {
            primary.alwaysReplies("hi");

            assertThat(assistant.answer("hello")).isEqualTo("hi");
        }
    }

    @Nested
    @SpringBootTest(classes = SupportApplication.class, properties = {
            "spring.ai.model.chat=aether", "aether.spring-ai.chat.options.model=support"})
    @AetherSpringTest
    class SpringAiOnAether {
        @Test
        void aChatClientIsRoutedToTheMocks(
                @Autowired ChatClient.Builder client, AetherTestGateway gateway, @AetherMock("primary") MockLlm primary,
                @AetherMock("fallback") MockLlm fallback) {
            primary.alwaysFails(Failure.serviceUnavailable());
            fallback.alwaysReplies("through the ChatClient");

            assertThat(client.build().prompt("hello").call().content()).isEqualTo("through the ChatClient");
            assertThatAether(gateway).failedOverFrom("primary").to("fallback");
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AnApplicationThatWrapsTheRouter {

        record ModelsAsked(List<String> names) {
        }

        @Bean
        ModelsAsked modelsAsked() {
            return new ModelsAsked(new CopyOnWriteArrayList<>());
        }

        @Bean
        ChatCompletionUseCase countingChat(AetherRouter router, ModelsAsked asked) {
            return request -> {
                asked.names().add(request.model());
                return router.chatCompletion().complete(request);
            };
        }
    }

    @Nested
    @SpringBootTest(classes = {SupportApplication.class, AnApplicationThatWrapsTheRouter.class})
    @AetherSpringTest
    @TestInstance(TestInstance.Lifecycle.PER_CLASS)
    class AWrappedUseCase {

        @AetherMock("primary")
        MockLlm primary;

        @Test
        void theWrapperStaysAndItsRouterIsTheTests(
                @Autowired SupportApplication.Assistant assistant, @Autowired AnApplicationThatWrapsTheRouter.ModelsAsked asked) {
            primary.alwaysReplies("wrapped");

            assertThat(assistant.answer("hello")).isEqualTo("wrapped");
            assertThat(asked.names()).containsOnly("support");
        }
    }
}
