package com.aether.gateway.testkit.spring.classpath;

import com.aether.gateway.testkit.MockLlm;
import com.aether.gateway.testkit.junit.AetherMock;
import com.aether.gateway.testkit.spring.AetherSpringTest;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.util.ClassUtils;

import static org.assertj.core.api.Assertions.assertThat;

/** Run by the starterOnlyTest task, on the classpath of an application that has the starter and no Spring AI. */
@EnabledIfSystemProperty(named = "aether.testkit.spring.classpath", matches = "starter-only")
@SpringBootTest(classes = SupportApplication.class)
@AetherSpringTest
class StarterOnlyClasspathTest {

    @Test
    void theSliceNeedsNoSpringAi(@Autowired SupportApplication.Assistant assistant, @AetherMock("primary") MockLlm primary) {
        assertThat(ClassUtils.isPresent("org.springframework.ai.chat.model.ChatModel", null)).isFalse();
        primary.alwaysReplies("hi");

        assertThat(assistant.answer("hello")).isEqualTo("hi");
    }
}
