package com.aether.gateway.starter.guide;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.credentials.ProviderCredentialVault;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/** The beans the starter guide shows, together in one application context on the starter. */
@Import(HermeticProviders.class)
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {
        "aether.routing.location=classpath:guide-routing.yaml",
        "aether.credentials.master-key=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE="})
@SpringBootTest(properties = {
        "aether.routing.circuit-breaker.window=1000",
        "aether.routing.circuit-breaker.minimum-calls=1000"})
class SupportApiTest {

    @Autowired
    Assistant assistant;

    @Autowired
    StreamingAssistant streaming;

    @Autowired
    PricedAssistant priced;

    @Autowired
    TeamCredentials credentials;

    @Autowired
    ProviderCredentialVault vault;

    @Autowired
    CircuitBreakerRegistry breakers;

    @Test
    void aBeanAsksThroughTheWrappedUseCase(CapturedOutput output) {
        assertThat(assistant.ask("Where is my order?")).isEqualTo("Echo: Where is my order?");
        assertThat(output).contains("Asking smart");
    }

    @Test
    void aBeanStreams() {
        StringBuilder shown = new StringBuilder();

        ProviderResponse response = streaming.ask("Where is my order?", shown::append);

        assertThat(shown).hasToString("Echo: Where is my order?");
        assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class, answer -> {
            assertThat(answer.message().content()).isEqualTo("Echo: Where is my order?");
            assertThat(answer.servedByProvider()).isEqualTo("echo");
        });
    }

    @Test
    void anAnswerIsLoggedWithItsProviderTokensAndCost(CapturedOutput output) {
        priced.ask(ChatCompletionRequest.builder("smart").user("Hello").build());

        assertThat(output).containsPattern("echo/echo-1 used \\d+ tokens, cost 0\\.\\d+ USD, ignored \\[]");
    }

    @Test
    void anInHouseProviderTypeGetsTheKeyOfTheTestsOwnEnvironment() {
        ProviderResponse response = priced.ask(ChatCompletionRequest.builder("house").user("Hello").build());

        assertThat(response).isInstanceOfSatisfying(ProviderResponse.Completion.class,
                answer -> assertThat(answer.message().content()).isEqualTo("key test-key"));
    }

    @Test
    void aSecretIsStoredInTheVault() {
        credentials.store("sk-team-a");

        assertThat(vault.reveal("team-a-openai")).contains("sk-team-a");
    }

    @Test
    void theBreakersAreSetNotToOpen() {
        assertThat(breakers.circuitBreaker("echo:echo-1").getCircuitBreakerConfig().getMinimumNumberOfCalls()).isEqualTo(1000);
    }
}
