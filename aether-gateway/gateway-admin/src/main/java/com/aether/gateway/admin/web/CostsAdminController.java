package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.tiering.TierSavingsLedger;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger.RouteSavings;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * Issue #28: {@code GET /admin/costs}. The {@code tiering} section totals
 * tiered routes' cost and their estimated savings against always using the
 * strong tier, over the requests the request log holds plus those since startup.
 */
@RestController
public class CostsAdminController {

    record TieringCostsDto(long requests, long cheapRequests, BigDecimal costUsd, BigDecimal estimatedSavingsUsd, List<RouteSavings> routes) {
    }

    record CostsDto(TieringCostsDto tiering) {
    }

    private final TierSavingsLedger ledger;

    public CostsAdminController(TierSavingsLedger ledger) {
        this.ledger = ledger;
    }

    @GetMapping("/admin/costs")
    public ResponseEntity<CostsDto> costs() {
        List<RouteSavings> routes = ledger.snapshot();
        return ResponseEntity.ok(new CostsDto(new TieringCostsDto(
                routes.stream().mapToLong(RouteSavings::requests).sum(),
                routes.stream().mapToLong(RouteSavings::cheapRequests).sum(),
                routes.stream().map(RouteSavings::costUsd).reduce(BigDecimal.ZERO, BigDecimal::add),
                routes.stream().map(RouteSavings::estimatedSavingsUsd).reduce(BigDecimal.ZERO, BigDecimal::add),
                routes)));
    }
}
