package com.example.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.aether.gateway.core.domain.ProviderResponse.StreamChunk;
import com.aether.gateway.core.port.ChatStreamUseCase;
import com.aether.gateway.testkit.AetherTestGateway;
import com.aether.gateway.testkit.MockLlm;
import java.time.Duration;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** Whatever breaks a stream, the customer's page is told so in the stream and not left with a dropped connection. */
class SupportStreamFailureTest {

    /** A stream that hands over one piece and then fails in a way that is no provider's failure. */
    private static final ChatStreamUseCase BREAKING = request -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
        private boolean started;

        @Override
        public void request(long n) {
            if (started) {
                subscriber.onError(new IllegalStateException("a bug in an observer"));
                return;
            }
            started = true;
            subscriber.onNext(new StreamChunk("c1", 0, "On its ", false));
        }

        @Override
        public void cancel() {
        }
    });

    @Test
    void aFailureThatIsNotTheProvidersEndsTheStreamWithAnErrorEventToo() {
        AetherTestGateway gateway = AetherTestGateway.of(MockLlm.named("primary"));
        MockMvcTester mvc = MockMvcTester.of(
                new SupportController(Assistants.assistantOn(gateway, BREAKING), new SimpleAsyncTaskExecutor()));

        assertThat(mvc.post().uri("/support/answers/stream").contentType(MediaType.APPLICATION_JSON)
                .content("{\"question\": \"Where is my parcel?\"}").exchange(Duration.ofSeconds(10)))
                .hasStatusOk().bodyText()
                .contains("event:delta\ndata:{\"text\":\"On its \"}\n\n")
                .contains("event:error\n", "\"code\":\"stream_failed\"")
                .doesNotContain("a bug in an observer", "event:summary");
    }
}
