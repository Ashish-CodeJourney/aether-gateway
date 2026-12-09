package com.aether.gateway.admin.web;

import com.aether.gateway.core.domain.receipt.ReceiptSavingsLedger;
import com.aether.gateway.core.domain.receipt.ReceiptSavingsLedger.KeySavings;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger;
import com.aether.gateway.core.domain.tiering.TierSavingsLedger.RouteSavings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/**
 * Issue #28: {@code GET /admin/costs}. The {@code tiering} section totals
 * tiered routes' cost and their estimated savings against always using the
 * strong tier, over the requests the request log holds plus those since startup.
 * Issue #108: the {@code keys} section totals each key's signed receipts
 * (empty while receipts are off).
 */
@RestController
public class CostsAdminController {

    record TieringCostsDto(long requests, long cheapRequests, BigDecimal costUsd, BigDecimal estimatedSavingsUsd, List<RouteSavings> routes) {
    }

    record CostsDto(TieringCostsDto tiering, List<KeySavings> keys) {
    }

    private final TierSavingsLedger ledger;
    private final ReceiptSavingsLedger receipts;

    public CostsAdminController(TierSavingsLedger ledger) {
        this(ledger, new ReceiptSavingsLedger());
    }

    @Autowired
    public CostsAdminController(TierSavingsLedger ledger, ReceiptSavingsLedger receipts) {
        this.ledger = ledger;
        this.receipts = receipts;
    }

    @GetMapping("/admin/costs")
    public ResponseEntity<CostsDto> costs() {
        List<RouteSavings> routes = ledger.snapshot();
        return ResponseEntity.ok(new CostsDto(new TieringCostsDto(
                routes.stream().mapToLong(RouteSavings::requests).sum(),
                routes.stream().mapToLong(RouteSavings::cheapRequests).sum(),
                routes.stream().map(RouteSavings::costUsd).reduce(BigDecimal.ZERO, BigDecimal::add),
                routes.stream().map(RouteSavings::estimatedSavingsUsd).reduce(BigDecimal.ZERO, BigDecimal::add),
                routes), receipts.snapshot()));
    }
}
