package com.aether.gateway.testkit.spring.springai.guide;

import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.testkit.spring.AetherCassette;
import com.aether.gateway.testkit.spring.SpringAiCassettes;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = {"cache.key=customer", "crm.pin=998877"})
@SpringAiCassettes
class ChosenSecretsTest {

    @Autowired OrderAssistant assistant;

    @Test
    @AetherCassette(notSecret = "cache.key", alsoSecret = "crm.pin", alsoSecretValues = "Project Bluebird")
    void findsACustomer() {
        assertThat(assistant.ask("Which customer has the PIN 998877?")).isEqualTo("The customer behind [SECRET_2] has it.");
    }
}
