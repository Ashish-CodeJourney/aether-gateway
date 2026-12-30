package com.aether.gateway.testkit.spring;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.domain.provider.BuiltInProviderTypes;
import com.aether.gateway.core.port.ChatCompletionUseCase;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.Failure;
import com.aether.gateway.testkit.spring.app.SupportApplication;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import static com.aether.gateway.testkit.assertj.AetherAssertions.assertThatAether;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The slice does not know one provider from another. The routing file
 * names every built-in type, each under its own name, with no key set and
 * no host that exists; a type added to the gateway and not to the file
 * fails the first test.
 */
@SpringBootTest(classes = SupportApplication.class, properties = "aether.routing.location=classpath:routing-every-type.yaml")
@AetherSpringTest
class EveryProviderTypeTest {

    @Autowired
    ChatCompletionUseCase chat;

    static Collection<String> types() {
        return BuiltInProviderTypes.sorted();
    }

    @Test
    void theRoutingFileNamesEveryBuiltInType(AetherTestGateway gateway) {
        assertThat(types()).isNotEmpty().allSatisfy(type -> assertThat(gateway.mock(type).providerName()).isEqualTo(type));
    }

    @ParameterizedTest
    @MethodSource("types")
    void aMockAnswersFailsAndRecoversTheSameWayWhateverTheType(String type, AetherTestGateway gateway) {
        gateway.mock(type).when(request -> true).thenFail(Failure.rateLimited()).thenReply("from " + type);

        ProviderResponse answer = chat.complete(new ChatCompletionRequest("to-" + type, List.of(new ChatMessage("user", "hello")), false));

        assertThat(answer).isInstanceOfSatisfying(ProviderResponse.Completion.class, completion -> {
            assertThat(completion.servedByProvider()).isEqualTo(type);
            assertThat(completion.servedModel()).isEqualTo("the-model");
        });
        assertThatAether(gateway).attempted(type, type).madeNoExternalProviderCalls();
        assertThat(Set.copyOf(gateway.lastCall().attemptedProviders())).containsExactly(type);
    }
}
