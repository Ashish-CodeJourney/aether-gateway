package com.aether.gateway.testkit.spring;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The guard of this module's own tests: a call that would leave the machine fails, and fails its test. */
@Isolated("a test beside it would be blamed for the call")
class OnlyThisMachineTest {

    @Fixture
    static class CallsAProviderAndHidesIt {
        @Test
        void swallows() throws InterruptedException {
            try (HttpClient client = HttpClient.newHttpClient()) {
                client.send(HttpRequest.newBuilder(URI.create("https://llm-provider.example/v1")).build(), BodyHandlers.ofString());
            } catch (java.io.IOException hidden) {
                assertThat(hidden).hasStackTraceContaining("UnresolvedAddress");
            }
        }
    }

    @Test
    void aTestThatCallsAnotherHostFails() {
        assertThat(Engine.onlyFailure(Engine.run(Map.of(), CallsAProviderAndHidesIt.class))).hasMessageContaining("llm-provider.example");
    }

    @Test
    void thisMachineIsKnown() throws UnknownHostException {
        assertThat(InetAddress.getByName("localhost").isLoopbackAddress()).isTrue();
    }
}
