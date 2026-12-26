package com.aether.gateway.testkit.junit;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.UnmatchedRequestError;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@AetherTest
class AetherExtensionTest {

    @Test
    void injectsAGatewayOnAPrimaryAndAFallbackByDefault(
            AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("fallback") MockLlm fallback) {
        primary.alwaysFails(Failure.serviceUnavailable());
        fallback.alwaysReplies("from fallback");

        assertThat(gateway.chat("gpt-4o", "hello").text()).isEqualTo("from fallback");
        assertThatAether(gateway).attempted("primary", "fallback");
    }

    @Test
    void theInjectedMocksAreTheGatewaysOwn(AetherTestGateway gateway, @AetherMock("primary") MockLlm primary, @AetherMock("primary") MockLlm again) {
        assertThat(primary).isSameAs(gateway.mock("primary")).isSameAs(again);
    }

    @RepeatedTest(5)
    void everyTestStartsWithNothingScriptedAndAnEmptyLog(AetherTestGateway gateway, @AetherMock("primary") MockLlm primary) {
        assertThat(gateway.calls()).isEmpty();
        assertThat(primary.requests()).isEmpty();
        assertThatThrownBy(() -> primary.invoke(new com.aether.gateway.core.domain.ChatCompletionRequest(
                "gpt-4o", java.util.List.of(new com.aether.gateway.core.domain.ChatMessage("user", "hi")), false)))
                .isInstanceOf(UnmatchedRequestError.class);
        primary.reset().alwaysReplies("scripted by this repetition only");

        gateway.chat("gpt-4o", "hello");

        assertThat(gateway.calls()).hasSize(1);
    }

    @Test
    @AetherTest(providers = {"openai", "anthropic", "local"}, maxRetriesPerProvider = 1)
    void aTestCanDeclareItsOwnProvidersAndRetries(
            AetherTestGateway gateway, @AetherMock("openai") MockLlm openai, @AetherMock("anthropic") MockLlm anthropic,
            @AetherMock("local") MockLlm local) {
        openai.alwaysFails(Failure.rateLimited());
        anthropic.alwaysFails(Failure.serviceUnavailable());
        local.alwaysReplies("from local");

        gateway.chat("gpt-4o", "hello");

        assertThatAether(gateway).attempted("openai", "openai", "anthropic", "anthropic", "local").usedProvider("local");
    }

    @Nested
    class WithFieldsAndLifecycleMethods {

        AetherTestGateway gateway;
        @AetherMock("primary")
        private MockLlm primary;
        @AetherMock("fallback")
        MockLlm fallback;
        private MockLlm scriptedInBeforeEach;

        @BeforeEach
        void script(@AetherMock("fallback") MockLlm sameFallback) {
            sameFallback.alwaysReplies("scripted before the test");
            scriptedInBeforeEach = sameFallback;
        }

        @Test
        void fieldsAreInjectedBeforeLifecycleMethodsAndShareTheTestsGateway(AetherTestGateway parameter) {
            primary.alwaysFails(Failure.serviceUnavailable());

            assertThat(gateway).isSameAs(parameter);
            assertThat(fallback).isSameAs(scriptedInBeforeEach).isSameAs(gateway.mock("fallback"));
            assertThat(gateway.chat("gpt-4o", "hello").text()).isEqualTo("scripted before the test");
        }

        @AfterEach
        void theGatewayIsStillUsableInAfterEach(AetherTestGateway stillOpen) {
            assertThat(stillOpen).isSameAs(gateway);
            assertThat(stillOpen.calls()).hasSize(1);
        }
    }

    @Nested
    @AetherTest(providers = "only")
    class WithItsOwnProviders {

        @Test
        void aNestedClassCanDeclareItsOwnProviders(AetherTestGateway gateway, @AetherMock("only") MockLlm only) {
            only.alwaysReplies("hi");

            gateway.chat("gpt-4o", "hello");

            assertThatAether(gateway).attempted("only");
        }
    }

    @Nested
    class InheritingTheEnclosingClass {

        @Test
        void aNestedClassUsesTheEnclosingClassesGatewaySettings(@AetherMock("fallback") MockLlm fallback) {
            assertThat(fallback.providerName()).isEqualTo("fallback");
        }
    }
}
