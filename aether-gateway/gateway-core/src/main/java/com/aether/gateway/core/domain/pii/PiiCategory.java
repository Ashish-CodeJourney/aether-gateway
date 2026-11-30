package com.aether.gateway.core.domain.pii;

public enum PiiCategory {
    SECRET,
    EMAIL,
    IBAN,
    CREDIT_CARD,
    SSN,
    IP_ADDRESS,
    PHONE;

    public static PiiCategory parse(String raw) {
        try {
            return valueOf(raw.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown pii category '" + raw + "'", e);
        }
    }
}
