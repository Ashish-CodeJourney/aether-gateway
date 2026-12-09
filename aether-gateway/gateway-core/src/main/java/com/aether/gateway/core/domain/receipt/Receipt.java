package com.aether.gateway.core.domain.receipt;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * Issue #108: what one request cost, what it would have cost without the
 * gateway, and why. Money is carried as decimal strings so the canonical
 * form never depends on floating-point formatting.
 *
 * <p>{@link #canonicalJson()} is the exact byte sequence that is signed:
 * keys in lexicographic order, no whitespace, {@code null} for absent
 * optional fields, strings escaped per RFC 8259.
 */
public record Receipt(
        String receiptId,
        BigDecimal costUsd,
        BigDecimal costWithoutGatewayUsd,
        long tokensSaved,
        BigDecimal costSavedUsd,
        String requestedModel,
        String servedModel,
        String routeAlias,
        String tier,
        String abArm,
        String cache,
        boolean fallbackUsed,
        List<String> optimizationsApplied) {

    public Receipt {
        Objects.requireNonNull(receiptId, "receiptId");
        Objects.requireNonNull(costUsd, "costUsd");
        Objects.requireNonNull(costWithoutGatewayUsd, "costWithoutGatewayUsd");
        Objects.requireNonNull(costSavedUsd, "costSavedUsd");
        Objects.requireNonNull(cache, "cache");
        optimizationsApplied = List.copyOf(optimizationsApplied);
    }

    public String canonicalJson() {
        return "{" + fields() + "}";
    }

    String fields() {
        return "\"ab_arm\":" + string(abArm)
                + ",\"cache\":" + string(cache)
                + ",\"cost_saved_usd\":" + string(costSavedUsd.toPlainString())
                + ",\"cost_usd\":" + string(costUsd.toPlainString())
                + ",\"cost_without_gateway_usd\":" + string(costWithoutGatewayUsd.toPlainString())
                + ",\"fallback_used\":" + fallbackUsed
                + ",\"optimizations_applied\":[" + String.join(",", optimizationsApplied.stream().map(Receipt::string).toList()) + "]"
                + ",\"receipt_id\":" + string(receiptId)
                + ",\"requested_model\":" + string(requestedModel)
                + ",\"route_alias\":" + string(routeAlias)
                + ",\"served_model\":" + string(servedModel)
                + ",\"tier\":" + string(tier)
                + ",\"tokens_saved\":" + tokensSaved;
    }

    static String string(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder("\"");
        value.chars().forEach(c -> out.append(escape((char) c)));
        return out.append('"').toString();
    }

    private static String escape(char c) {
        return switch (c) {
            case '"' -> "\\\"";
            case '\\' -> "\\\\";
            case '\n' -> "\\n";
            case '\r' -> "\\r";
            case '\t' -> "\\t";
            case '\b' -> "\\b";
            case '\f' -> "\\f";
            default -> c < 0x20 ? String.format("\\u%04x", (int) c) : String.valueOf(c);
        };
    }
}
