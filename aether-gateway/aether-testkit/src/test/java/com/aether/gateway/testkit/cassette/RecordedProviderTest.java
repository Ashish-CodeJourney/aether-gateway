package com.aether.gateway.testkit.cassette;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ChatMessage;
import com.aether.gateway.core.domain.EmbeddingOutcome;
import com.aether.gateway.core.domain.EmbeddingRequest;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.router.routing.BuiltByItsFirstCall;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** While recording, what the router can ask a provider is answered by the real one, whatever stands in front of it. */
class RecordedProviderTest {

    static Stream<Method> optionalQuestionsToAnAdapter() {
        return Stream.concat(Stream.of(ProviderAdapter.class.getMethods()).filter(Method::isDefault),
                Stream.of(BuiltByItsFirstCall.class.getMethods()).filter(question -> Modifier.isAbstract(question.getModifiers())));
    }

    private static Object argument(Class<?> type) {
        if (type == ChatCompletionRequest.class) {
            return new ChatCompletionRequest("m", List.of(ChatMessage.user("hello")), false);
        }
        return type == EmbeddingRequest.class ? new EmbeddingRequest("m", List.of("hello"), null) : "key-1";
    }

    private static Object answer(Class<?> type) {
        if (type == boolean.class) {
            return true;
        }
        if (type == String.class) {
            return "p";
        }
        if (type == EmbeddingOutcome.class) {
            return EmbeddingOutcome.unsupportedBy("p");
        }
        if (type == OptionalInt.class) {
            return OptionalInt.of(3);
        }
        return type == Set.class ? Set.of() : Optional.empty();
    }

    @ParameterizedTest
    @MethodSource("optionalQuestionsToAnAdapter")
    void theRealProviderIsAsked(Method question) throws ReflectiveOperationException {
        List<Method> asked = new ArrayList<>();
        ProviderAdapter real = (ProviderAdapter) Proxy.newProxyInstance(ProviderAdapter.class.getClassLoader(),
                new Class<?>[]{ProviderAdapter.class, BuiltByItsFirstCall.class}, (proxy, method, arguments) -> {
                    asked.add(method);
                    return answer(method.getReturnType());
                });
        Object[] arguments = Stream.of(question.getParameterTypes()).map(RecordedProviderTest::argument).toArray();

        CassetteSession session = CassetteSession.builder().store(CassetteStore.inMemory()).name("asked").mode(CassetteMode.RECORD)
                .environment(RecordingEnvironment.of(property -> null, variable -> null)).open();
        question.invoke(session.provider(real), arguments);

        assertThat(asked).contains(question);
    }
}
