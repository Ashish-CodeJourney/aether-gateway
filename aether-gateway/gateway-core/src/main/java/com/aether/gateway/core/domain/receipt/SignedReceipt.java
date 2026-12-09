package com.aether.gateway.core.domain.receipt;

/**
 * Issue #108: a receipt plus its Ed25519 signature (base64url, no padding)
 * over {@link Receipt#canonicalJson()} and the id of the key that made it.
 * {@link #toJson()} is the receipt's own fields followed by
 * {@code signature} and {@code signing_key_id}; a verifier drops those two
 * keys and re-canonicalises the rest.
 */
public record SignedReceipt(Receipt receipt, String signingKeyId, String signature) {

    public String toJson() {
        return "{" + receipt.fields()
                + ",\"signature\":" + Receipt.string(signature)
                + ",\"signing_key_id\":" + Receipt.string(signingKeyId)
                + "}";
    }
}
