package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.RouteConfig;
import com.aether.gateway.core.port.ProviderAdapter;
import com.aether.gateway.core.port.RoutingReloadUseCase;
import com.aether.gateway.router.routing.RoutingSource;
import com.aether.gateway.router.routing.RoutingConfigurationException;
import com.aether.gateway.router.routing.UnknownProviderTypeException;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class RoutesControllerTest {

    private static final RoutingSource NO_ROUTES = new RoutingSource() {
        @Override
        public Optional<RouteConfig> routeFor(String alias) {
            return Optional.empty();
        }

        @Override
        public Optional<ProviderAdapter> adapterFor(String providerName) {
            return Optional.empty();
        }

        @Override
        public Map<String, RouteConfig> allRoutes() {
            return Map.of();
        }
    };

    private static WebTestClient clientFor(RoutingReloadUseCase useCase) {
        return WebTestClient.bindToController(new RoutesController(useCase, NO_ROUTES, Schedulers.immediate())).build();
    }

    @Test
    void reloadsTheRoutingPolicyWithoutARestart() {
        var reloads = new AtomicInteger();

        clientFor(reloads::incrementAndGet).post()
                .uri("/admin/routes/reload")
                .exchange()
                .expectStatus().isOk();

        assertThat(reloads.get()).isEqualTo(1);
    }

    @Test
    void reportsAnUnknownProviderTypeAsABadRequestThatNamesTheTypesThatExist() {
        RoutingReloadUseCase mistyped = () -> {
            throw new UnknownProviderTypeException("claude", "antropic", List.of("anthropic", "openai"));
        };

        clientFor(mistyped).post()
                .uri("/admin/routes/reload")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody(String.class)
                .value(body -> assertThat(body)
                        .contains("Provider 'claude' has unknown type 'antropic'")
                        .contains("anthropic, openai")
                        .contains("ProviderAdapterFactory"));
    }

    @Test
    void reportsARejectedRoutingFileAsABadRequestWithItsReason() {
        RoutingReloadUseCase missingSetting = () -> {
            throw new RoutingConfigurationException(
                    "Provider 'local' of type 'openai-compatible' requires 'baseUrl': the base URL of the endpoint");
        };

        clientFor(missingSetting).post()
                .uri("/admin/routes/reload")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody(String.class)
                .value(body -> assertThat(body).contains("Provider 'local' of type 'openai-compatible' requires 'baseUrl'"));
    }
}
