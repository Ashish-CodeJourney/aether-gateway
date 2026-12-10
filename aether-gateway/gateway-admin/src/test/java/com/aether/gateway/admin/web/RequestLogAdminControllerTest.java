package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.RequestLogCursor;
import com.aether.gateway.core.domain.RequestLogEntry;
import com.aether.gateway.core.port.RequestLogQueryPort;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.scheduler.Schedulers;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class RequestLogAdminControllerTest {

    private static final Instant AT = Instant.parse("2026-12-01T10:00:00.123456Z");
    private static final UUID LINKED_ID = UUID.fromString("6a2f4c1e-0000-4000-8000-00000000000a");
    private static final UUID CURSOR_ID = UUID.fromString("6a2f4c1e-0000-4000-8000-000000000009");

    private static RequestLogEntry entry(String model) {
        return new RequestLogEntry(
                UUID.randomUUID(), UUID.randomUUID(), null, "r", "p", model, null, null, false, "MISS", null,
                1, 1, BigDecimal.ONE, BigDecimal.ZERO, 1, 1, 1, List.of(), "OK", null, AT, null, List.of(), "cheap", "strong", "candidate")
                .withAttribution("acme-corp", "doc-summary")
                .withLinkedRequest(LINKED_ID);
    }

    private record FakeLog() implements RequestLogQueryPort {
        @Override
        public List<RequestLogEntry> recent(int limit) {
            return List.of(entry("recent-" + limit));
        }

        @Override
        public List<RequestLogEntry> olderThan(RequestLogCursor cursor, int limit) {
            return cursor.equals(new RequestLogCursor(AT, CURSOR_ID)) ? List.of(entry("older-" + limit)) : List.of();
        }
    }

    private static WebTestClient client() {
        return WebTestClient.bindToController(new RequestLogAdminController(new FakeLog(), Schedulers.immediate())).build();
    }

    @Test
    void withoutACursorTheNewestEntriesAreReturned() {
        client().get().uri("/admin/requests?limit=7")
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$[0].model").isEqualTo("recent-7");
    }

    @Test
    void eachEntryShowsTheTierThatServedItAndTheTierTheClassifierChose() {
        client().get().uri("/admin/requests")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].tier").isEqualTo("cheap")
                .jsonPath("$[0].tierClassified").isEqualTo("strong");
    }

    @Test
    void aJudgeCallShowsTheRequestItWasMadeFor() {
        client().get().uri("/admin/requests")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].linkedRequestId").isEqualTo(LINKED_ID.toString());
    }

    @Test
    void eachEntryShowsTheAbArmThatServedIt() {
        client().get().uri("/admin/requests")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].abArm").isEqualTo("candidate");
    }

    @Test
    void eachEntryShowsTheCustomerAndFeatureItWasAttributedTo() {
        client().get().uri("/admin/requests")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$[0].customerId").isEqualTo("acme-corp")
                .jsonPath("$[0].featureId").isEqualTo("doc-summary");
    }

    @Test
    void aCursorReturnsTheEntriesOlderThanIt() {
        client().get().uri("/admin/requests?limit=5&before={before}&beforeId={id}", AT.toString(), CURSOR_ID)
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$[0].model").isEqualTo("older-5");
    }

    @Test
    void halfACursorIsABadRequest() {
        client().get().uri("/admin/requests?before={before}", AT.toString())
                .exchange()
                .expectStatus().isBadRequest();
        client().get().uri("/admin/requests?beforeId={id}", CURSOR_ID)
                .exchange()
                .expectStatus().isBadRequest();
    }

    @Test
    void aMalformedCursorIsABadRequest() {
        client().get().uri("/admin/requests?before=yesterday&beforeId={id}", CURSOR_ID)
                .exchange()
                .expectStatus().isBadRequest();
        client().get().uri("/admin/requests?before={before}&beforeId=nope", AT.toString())
                .exchange()
                .expectStatus().isBadRequest();
    }
}
