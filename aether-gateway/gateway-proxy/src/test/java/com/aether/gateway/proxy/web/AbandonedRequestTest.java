package com.aether.gateway.proxy.web;

import com.aether.gateway.proxy.web.SettlementBench.Endpoint;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import reactor.core.Disposable;

import static com.aether.gateway.proxy.web.SettlementBench.await;
import static com.aether.gateway.proxy.web.SettlementBench.neverAnswers;
import static com.aether.gateway.proxy.web.SettlementBench.read;
import static org.assertj.core.api.Assertions.assertThat;

/** A client that goes away before any answer gives back what its request held, at once. */
@Timeout(60)
class AbandonedRequestTest {

    private final SettlementBench bench = new SettlementBench();

    private void abandonOneRequest(Endpoint endpoint) {
        Disposable client = read(bench.response(endpoint)).subscribe();
        await(bench.provider.called);
        client.dispose();
    }

    @ParameterizedTest
    @EnumSource(Endpoint.class)
    void whatItReservedIsReleasedInFull(Endpoint endpoint) {
        bench.provider = neverAnswers();

        abandonOneRequest(endpoint);

        bench.awaitCalls(3, 2);
        assertThat(bench.quota.calls).containsExactly("reserve", "settle at 0", "free the slot");
        assertThat(bench.spend.calls).containsExactly("hold", "release");
        assertThat(bench.quota.usedTokens()).isZero();
    }
}
