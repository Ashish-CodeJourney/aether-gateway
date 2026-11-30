package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.BudgetForecast;
import com.aether.gateway.core.port.BudgetForecastUseCase;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

class BudgetForecastControllerTest {

    private static final BudgetForecast FORECAST = new BudgetForecast(
            "key-1", YearMonth.of(2026, 11), Instant.parse("2026-11-16T00:00:00Z"), 0.5,
            6_000, 12_000, 10_000L, new BigDecimal("3.00"), new BigDecimal("6.00"), null);

    private record StubUseCase(List<BudgetForecast> forecasts) implements BudgetForecastUseCase {
        @Override
        public Optional<BudgetForecast> forecastFor(String keyId) {
            return forecasts.stream().filter(f -> f.keyId().equals(keyId)).findFirst();
        }

        @Override
        public List<BudgetForecast> forecastAll() {
            return forecasts;
        }
    }

    private static WebTestClient client() {
        return WebTestClient.bindToController(new BudgetForecastController(new StubUseCase(List.of(FORECAST)), Schedulers.immediate())).build();
    }

    @Test
    void returnsTheMonthEndForecastForOneKey() {
        client().get().uri("/admin/keys/key-1/forecast").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.key_id").isEqualTo("key-1")
                .jsonPath("$.month").isEqualTo("2026-11")
                .jsonPath("$.as_of").isEqualTo("2026-11-16T00:00:00Z")
                .jsonPath("$.elapsed_fraction").isEqualTo(0.5)
                .jsonPath("$.tokens_to_date").isEqualTo(6000)
                .jsonPath("$.projected_tokens").isEqualTo(12000)
                .jsonPath("$.token_budget").isEqualTo(10000)
                .jsonPath("$.token_utilization").isEqualTo(0.6)
                .jsonPath("$.projected_token_utilization").isEqualTo(1.2)
                .jsonPath("$.cost_to_date_usd").isEqualTo(3.00)
                .jsonPath("$.projected_cost_usd").isEqualTo(6.00)
                .jsonPath("$.usd_budget").doesNotHaveJsonPath()
                .jsonPath("$.projected_to_exceed_budget").isEqualTo(true);
    }

    @Test
    void anUnknownKeyIsNotFound() {
        client().get().uri("/admin/keys/missing/forecast").exchange().expectStatus().isNotFound();
    }

    @Test
    void listsForecastsForEveryKey() {
        client().get().uri("/admin/budget/forecast").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].key_id").isEqualTo("key-1")
                .jsonPath("$.length()").isEqualTo(1);
    }
}
