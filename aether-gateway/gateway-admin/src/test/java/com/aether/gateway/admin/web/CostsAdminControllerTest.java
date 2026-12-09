package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.receipt.Receipt;
import com.aether.gateway.core.domain.receipt.ReceiptSavingsLedger;
import com.aether.gateway.core.domain.tiering.Tier;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.math.BigDecimal;
import java.util.List;

class CostsAdminControllerTest {

    private static WebTestClient client(TierSavingsLedger ledger) {
        return WebTestClient.bindToController(new CostsAdminController(ledger)).build();
    }

    @Test
    void reportsTieredRouteSavingsAgainstAlwaysUsingTheStrongTier() {
        var ledger = new TierSavingsLedger();
        ledger.record("smart", Tier.CHEAP, new BigDecimal("0.002"), new BigDecimal("0.028"));
        ledger.record("smart", Tier.STRONG, new BigDecimal("0.030"), BigDecimal.ZERO);
        ledger.record("other", Tier.CHEAP, new BigDecimal("0.001"), new BigDecimal("0.003"));

        client(ledger).get().uri("/admin/costs").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.tiering.requests").isEqualTo(3)
                .jsonPath("$.tiering.cheapRequests").isEqualTo(2)
                .jsonPath("$.tiering.costUsd").isEqualTo(0.033)
                .jsonPath("$.tiering.estimatedSavingsUsd").isEqualTo(0.031)
                .jsonPath("$.tiering.routes[0].route").isEqualTo("other")
                .jsonPath("$.tiering.routes[1].route").isEqualTo("smart")
                .jsonPath("$.tiering.routes[1].requests").isEqualTo(2)
                .jsonPath("$.tiering.routes[1].cheapRequests").isEqualTo(1)
                .jsonPath("$.tiering.routes[1].costUsd").isEqualTo(0.032)
                .jsonPath("$.tiering.routes[1].estimatedSavingsUsd").isEqualTo(0.028);
    }

    @Test
    void reportsEachKeysReceiptSavingsTotals() {
        var receipts = new ReceiptSavingsLedger();
        receipts.record("key-a", new Receipt("rcpt_1", new BigDecimal("0"), new BigDecimal("0.02"), 1500, new BigDecimal("0.02"),
                "plain", "frontier-model", "plain", null, null, "exact", false, List.of("cache")));

        WebTestClient.bindToController(new CostsAdminController(new TierSavingsLedger(), receipts)).build()
                .get().uri("/admin/costs").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.keys[0].keyId").isEqualTo("key-a")
                .jsonPath("$.keys[0].receipts").isEqualTo(1)
                .jsonPath("$.keys[0].costUsd").isEqualTo(0)
                .jsonPath("$.keys[0].costWithoutGatewayUsd").isEqualTo(0.02)
                .jsonPath("$.keys[0].costSavedUsd").isEqualTo(0.02)
                .jsonPath("$.keys[0].tokensSaved").isEqualTo(1500);
    }

    @Test
    void reportsNoKeysWhenReceiptsAreOff() {
        client(new TierSavingsLedger()).get().uri("/admin/costs").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.keys").isEmpty();
    }

    @Test
    void reportsZeroesBeforeAnyTieredRequest() {
        client(new TierSavingsLedger()).get().uri("/admin/costs").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.tiering.requests").isEqualTo(0)
                .jsonPath("$.tiering.estimatedSavingsUsd").isEqualTo(0)
                .jsonPath("$.tiering.routes").isEmpty();
    }
}
