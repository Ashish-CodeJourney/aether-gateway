package com.example.support;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.AetherSpringTest;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * The routing file of the real-provider profile, exercised without a key
 * and without a network: every provider in it is a mock, so what is tested
 * is the chain an operator would run.
 */
@SpringBootTest(properties = "SUPPORT_ROUTE=anthropic-first")
@ActiveProfiles("providers")
@AetherSpringTest
class ProvidersProfileFailoverTest {

    @Autowired
    SupportAssistant assistant;

    @Test
    void theLastProviderOfTheChainAnswersWhenTheOthersAreDown(
            AetherTestGateway gateway,
            @AetherMock("anthropic") MockLlm anthropic,
            @AetherMock("ollama") MockLlm ollama,
            @AetherMock("openai-compatible") MockLlm openAiCompatible) {
        anthropic.alwaysFails(Failure.rateLimited());
        ollama.alwaysFails(Failure.timeout(Duration.ofSeconds(30)));
        openAiCompatible.alwaysReplies("We open at 9am.");

        SupportAnswer answer = assistant.answer("When do you open?");

        assertThat(answer.answer()).isEqualTo("We open at 9am.");
        assertThat(answer.provider()).isEqualTo("openai-compatible");
        assertThatAether(gateway).usedProvider("openai-compatible").madeNoExternalProviderCalls();
    }
}
