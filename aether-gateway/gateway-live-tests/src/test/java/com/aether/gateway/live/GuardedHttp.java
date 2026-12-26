package com.aether.gateway.live;

import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;

/**
 * The only HTTP clients the adapters under test are given. Both count
 * every outgoing request against the {@link SpendGuard} before sending
 * it, so the ceiling holds whatever an adapter does internally (token
 * exchanges and multi-step batch calls included).
 */
record GuardedHttp(SpendGuard guard) {

    static final Duration READ_TIMEOUT = Duration.ofSeconds(60);

    static GuardedHttp limitedTo(SpendGuard guard) {
        return new GuardedHttp(guard);
    }

    RestClient.Builder rest() {
        var requestFactory = new JdkClientHttpRequestFactory();
        requestFactory.setReadTimeout(READ_TIMEOUT);
        return RestClient.builder()
                .requestFactory(requestFactory)
                .requestInterceptor((request, body, execution) -> {
                    guard.admit();
                    return execution.execute(request, body);
                });
    }

    WebClient.Builder web() {
        return WebClient.builder().filter((request, next) -> {
            guard.admit();
            return next.exchange(request);
        });
    }
}
