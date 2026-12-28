package com.aether.gateway.testkit.spring.classpath;

import com.aether.gateway.testkit.cassette.CassetteSession;
import com.aether.gateway.testkit.spring.AetherCassette;
import com.aether.gateway.testkit.spring.SpringAiCassettes;
import com.aether.gateway.testkit.spring.app.OrderAssistantApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.util.ClassUtils;

import static org.assertj.core.api.Assertions.assertThat;

/** Run by the springAiOnlyTest task, on the classpath of a Spring AI application without Aether's starter. */
@EnabledIfSystemProperty(named = "aether.testkit.spring.classpath", matches = "spring-ai-only")
@SpringBootTest(classes = OrderAssistantApplication.class, properties = {"spring.ai.model.chat=anthropic", "spring.ai.anthropic.chat.model=claude-haiku-5-5"})
@SpringAiCassettes
class SpringAiOnlyClasspathTest {

    @Test
    @AetherCassette(value = "committed/cancels-an-order", ignore = {"maxTokens", "temperature"})
    void aCommittedCassetteReplaysWithoutTheStarter(
            @Autowired OrderAssistantApplication.OrderAssistant assistant, @Autowired OrderAssistantApplication.Orders orders, CassetteSession cassette) {
        assertThat(ClassUtils.isPresent("com.aether.gateway.starter.AetherRouter", null)).isFalse();

        assertThat(assistant.ask("Cancel order 42")).isEqualTo("Order 42 is cancelled.");

        assertThat(orders.cancelled()).containsExactly("42");
        cassette.verifyAllInteractionsUsed();
    }
}
