package com.aether.gateway.router.routing;

import com.aether.gateway.core.domain.ChatCompletionRequest;
import com.aether.gateway.core.domain.ProviderResponse;
import com.aether.gateway.core.port.ProviderAdapter;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** The adapters routing.yaml's providers are wrapped in pass on whose key a call is made with. */
class KeyOfCallerThroughWrappersTest {

    private static final ProviderAdapter KEY_1_BRINGS_ITS_OWN = new ProviderAdapter() {
        @Override
        public String providerName() {
            return "p";
        }

        @Override
        public ProviderResponse invoke(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Flow.Publisher<ProviderResponse.StreamChunk> invokeStreaming(ChatCompletionRequest request) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean usesKeyOfCaller(String apiKeyId) {
            return "key-1".equals(apiKeyId);
        }
    };

    @Test
    void throughTheAddressCheck() {
        ProviderAdapter checked = new AddressCheckedProviderAdapter(KEY_1_BRINGS_ITS_OWN, null);

        assertThat(checked.usesKeyOfCaller("key-1")).isTrue();
        assertThat(checked.usesKeyOfCaller("key-2")).isFalse();
    }

    @Test
    void throughAProviderBuiltAfterTheFileWasLoaded() {
        AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        ProviderAdapter deferred = new DeferredProviderAdapter("p", () -> KEY_1_BRINGS_ITS_OWN, now::get, warning -> { }, "not resolved");
        assertThat(deferred.usesKeyOfCaller("key-2")).as("nobody can say yet, so it may").isTrue();

        now.set(Instant.EPOCH.plus(Duration.ofHours(1)));
        deferred.countInputTokens(null);

        assertThat(deferred.usesKeyOfCaller("key-1")).isTrue();
        assertThat(deferred.usesKeyOfCaller("key-2")).isFalse();
    }
}
