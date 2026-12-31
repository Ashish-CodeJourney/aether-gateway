package com.aether.gateway.proxy.web;

import com.aether.gateway.proxy.config.CutExchangesConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.server.context.WebServerGracefulShutdownLifecycle;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.support.DefaultLifecycleProcessor;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(30)
class CutAtShutdownTest {

    private final ExchangeEnd.Filter filter = new ExchangeEnd.Filter();
    private final List<String> events = new CopyOnWriteArrayList<>();

    private record Open(Disposable connection, CompletableFuture<String> endedAs) {
    }

    private Open open() {
        CompletableFuture<String> endedAs = new CompletableFuture<>();
        Disposable connection = filter.filter(MockServerWebExchange.from(MockServerHttpRequest.get("/")), exchange -> Mono.deferContextual(context ->
                Mono.<Void>never().doOnCancel(() -> endedAs.complete(ExchangeEnd.of(context).cancelledAs())))).subscribe();
        return new Open(connection, endedAs);
    }

    @Test
    void whoEndedARequestDependsOnWhereInTheShutdownItEnds() {
        new ApplicationContextRunner()
                .withUserConfiguration(CutExchangesConfig.class)
                .withBean(ExchangeEnd.Filter.class, () -> filter)
                .withBean("drains", SmartLifecycle.class, () -> closing(WebServerGracefulShutdownLifecycle.SMART_LIFECYCLE_PHASE, "leaves while the rest is answered", open()))
                .withBean("closes", SmartLifecycle.class, () -> closing(WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE, "closed by the web server", open()))
                .withBean("quota", SmartLifecycle.class, () -> waitingFor(WebServerApplicationContext.START_STOP_LIFECYCLE_PHASE - 1024, "left open", open()))
                .run(context -> {
                    context.getBean(DefaultLifecycleProcessor.class).stop();

                    assertThat(events).containsExactly(
                            "leaves while the rest is answered: request_cancelled",
                            "closed by the web server: gateway_shutdown",
                            "left open: gateway_shutdown");
                });
    }

    private SmartLifecycle closing(int phase, String what, Open open) {
        return atStop(phase, () -> {
            open.connection().dispose();
            events.add(what + ": " + open.endedAs().join());
        });
    }

    private SmartLifecycle waitingFor(int phase, String what, Open open) {
        return atStop(phase, () -> events.add(what + ": " + open.endedAs().completeOnTimeout("not ended", 3, TimeUnit.SECONDS).join()));
    }

    private static SmartLifecycle atStop(int phase, Runnable work) {
        return new SmartLifecycle() {
            private volatile boolean running;

            @Override
            public void start() {
                running = true;
            }

            @Override
            public void stop() {
                running = false;
                work.run();
            }

            @Override
            public boolean isRunning() {
                return running;
            }

            @Override
            public int getPhase() {
                return phase;
            }
        };
    }
}
