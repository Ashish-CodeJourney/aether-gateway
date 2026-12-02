package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.UsageAggregate;
import com.aether.gateway.core.port.UsageQueryPort;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class UsageAdminControllerTest {

    private static final String WINDOW = "from=2026-11-01T00:00:00Z&to=2026-12-01T00:00:00Z";
    private static final UUID KEY = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private record Recorded(List<Optional<UUID>> keyFilters) implements UsageQueryPort {
        @Override
        public List<UsageAggregate> query(Instant from, Instant to, String groupBy, Optional<UUID> apiKeyId) {
            keyFilters.add(apiKeyId);
            return List.of(new UsageAggregate("gpt", 2, 10, 5, new BigDecimal("0.01"), BigDecimal.ZERO));
        }
    }

    private static WebTestClient client(Recorded port) {
        return WebTestClient.bindToController(new UsageAdminController(port, Schedulers.immediate())).build();
    }

    @Test
    void passesNoKeyFilterWhenNoneIsGiven() {
        var port = new Recorded(new ArrayList<>());

        client(port).get().uri("/admin/usage?" + WINDOW + "&groupBy=model").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(1);

        assertThat(port.keyFilters()).containsExactly(Optional.empty());
    }

    @Test
    void limitsUsageToTheGivenKey() {
        var port = new Recorded(new ArrayList<>());

        client(port).get().uri("/admin/usage?" + WINDOW + "&groupBy=model&apiKeyId=" + KEY).exchange()
                .expectStatus().isOk();

        assertThat(port.keyFilters()).containsExactly(Optional.of(KEY));
    }

    @Test
    void rejectsAKeyIdThatIsNotAUuid() {
        var port = new Recorded(new ArrayList<>());

        client(port).get().uri("/admin/usage?" + WINDOW + "&groupBy=model&apiKeyId=nope").exchange()
                .expectStatus().isBadRequest();

        assertThat(port.keyFilters()).isEmpty();
    }
}
