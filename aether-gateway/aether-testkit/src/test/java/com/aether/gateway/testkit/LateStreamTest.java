package com.aether.gateway.testkit;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import org.junit.jupiter.api.Test;

import java.util.concurrent.Flow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A stream is a call when it is subscribed to, which can be after the test it was asked for in. */
class LateStreamTest {

    @Test
    void aStreamThatIsReadOnceItsTestIsOverSaysSoAndCallsNoProvider() {
        MockLlm primary = MockLlm.named("primary").alwaysReplies("hi");
        AetherTestGateway gateway = AetherTestGateway.builder().providers(primary).build();
        Flow.Publisher<StreamChunk> stream = gateway.stream(ChatCompletionRequest.builder("chat").user("hello").streamed().build());
        gateway.close();

        assertThatThrownBy(() -> StreamResult.of(stream)).isInstanceOf(IllegalStateException.class).hasMessageContaining("This test gateway is closed").hasMessageContaining("read the stream before its test ends");
        assertThat(gateway.calls()).isEmpty();
    }
}
