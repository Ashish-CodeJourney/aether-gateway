package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.BreakerState;
import com.aether.gateway.core.domain.ProviderBreakerStatus;
import com.aether.gateway.core.domain.provider.ProviderProblem;
import com.aether.gateway.core.port.BreakerStatusUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Optional;

/**
 * Issue #198: provider health says, next to each breaker, whether the
 * gateway has credentials for the provider. A closed breaker alone used
 * to read as healthy for a provider that could not be called at all.
 */
class ProvidersControllerTest {

    private static final BreakerStatusUseCase TWO_PROVIDERS = new BreakerStatusUseCase() {
        @Override
        public List<ProviderBreakerStatus> allStatuses() {
            return List.of(
                    new ProviderBreakerStatus("openai", "gpt-4o", BreakerState.CLOSED),
                    new ProviderBreakerStatus("local", "llama", BreakerState.OPEN));
        }

        @Override
        public Optional<ProviderBreakerStatus> statusFor(String provider) {
            return allStatuses().stream().filter(status -> status.provider().equals(provider)).findFirst();
        }
    };

    private static WebTestClient clientFor(List<ProviderProblem> problems) {
        return WebTestClient.bindToController(new ProvidersController(TWO_PROVIDERS, () -> problems, Schedulers.immediate())).build();
    }

    @Test
    void healthMarksAProviderWithNoCredentialsAndSaysWhichVariableIsMissing() {
        var problems = List.of(new ProviderProblem("openai", ProviderProblem.Kind.CREDENTIALS_MISSING,
                "environment variable OPENAI_API_KEY (apiKeyEnvVar) is not set"));

        clientFor(problems).get().uri("/admin/providers/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.length()").isEqualTo(2)
                .jsonPath("$[0].provider").isEqualTo("openai")
                .jsonPath("$[0].model").isEqualTo("gpt-4o")
                .jsonPath("$[0].state").isEqualTo("CLOSED")
                .jsonPath("$[0].credentials").isEqualTo("missing")
                .jsonPath("$[0].credentials_detail").isEqualTo("environment variable OPENAI_API_KEY (apiKeyEnvVar) is not set")
                .jsonPath("$[1].provider").isEqualTo("local")
                .jsonPath("$[1].state").isEqualTo("OPEN")
                .jsonPath("$[1].credentials").isEqualTo("ok")
                .jsonPath("$[1].credentials_detail").doesNotExist();
    }

    @Test
    void healthReportsEveryProviderAsHavingCredentialsWhenNoneAreMissing() {
        clientFor(List.of()).get().uri("/admin/providers/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].credentials").isEqualTo("ok")
                .jsonPath("$[1].credentials").isEqualTo("ok");
    }

    @Test
    void theBreakerOfOneProviderKeepsItsShape() {
        clientFor(List.of()).get().uri("/admin/providers/local/breaker").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.provider").isEqualTo("local")
                .jsonPath("$.model").isEqualTo("llama")
                .jsonPath("$.state").isEqualTo("OPEN")
                .jsonPath("$.credentials").doesNotExist();
    }

    @Test
    void anUnknownProviderHasNoBreaker() {
        clientFor(List.of()).get().uri("/admin/providers/nobody/breaker").exchange().expectStatus().isNotFound();
    }

    @Test
    void healthSaysWhenAProvidersHostHasNotResolvedYetOrResolvesSomewhereItMayNotGo() {
        var problems = List.of(
                new ProviderProblem("openai", ProviderProblem.Kind.ADDRESS_UNVERIFIED,
                        "Provider 'openai' base URL host could not be resolved: api.openai.com"),
                new ProviderProblem("local", ProviderProblem.Kind.ADDRESS_REFUSED,
                        "Provider 'local' base URL resolves to a private/reserved address (10.1.2.3), rejected per F9.3"));

        clientFor(problems).get().uri("/admin/providers/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].address").isEqualTo("unverified")
                .jsonPath("$[0].address_detail").isEqualTo("Provider 'openai' base URL host could not be resolved: api.openai.com")
                .jsonPath("$[0].credentials").isEqualTo("ok")
                .jsonPath("$[1].address").isEqualTo("refused")
                .jsonPath("$[1].address_detail").isEqualTo(
                        "Provider 'local' base URL resolves to a private/reserved address (10.1.2.3), rejected per F9.3");
    }

    @Test
    void healthReportsAnAddressThatPassedTheCheckAsOk() {
        clientFor(List.of()).get().uri("/admin/providers/health").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].address").isEqualTo("ok")
                .jsonPath("$[0].address_detail").doesNotExist();
    }
}
