package com.aether.cli;

import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import tools.jackson.databind.JsonNode;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

@Command(name = "receipt", description = "Signed cost receipts.", subcommands = ReceiptCommands.Verify.class)
final class ReceiptCommands {

    private static final Set<String> SIGNATURE_FIELDS = Set.of("signature", "signing_key_id");

    static Optional<JsonNode> decode(String input) {
        String trimmed = input.strip();
        if (trimmed.startsWith("{")) {
            return Json.tryParse(trimmed).filter(JsonNode::isObject);
        }
        try {
            return Json.tryParse(new String(Base64.getUrlDecoder().decode(trimmed), StandardCharsets.UTF_8)).filter(JsonNode::isObject);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    static String canonical(JsonNode node) {
        if (node == null || node.isNull()) {
            return "null";
        }
        if (node.isObject()) {
            return node.propertyNames().stream()
                    .filter(name -> !SIGNATURE_FIELDS.contains(name))
                    .sorted()
                    .map(name -> string(name) + ":" + canonical(node.get(name)))
                    .collect(Collectors.joining(",", "{", "}"));
        }
        if (node.isArray()) {
            return StreamSupport.stream(node.spliterator(), false).map(ReceiptCommands::canonical).collect(Collectors.joining(",", "[", "]"));
        }
        if (node.isString()) {
            return string(node.asString());
        }
        return node.toString();
    }

    private static String string(String value) {
        return value.chars().mapToObj(c -> escape((char) c)).collect(Collectors.joining("", "\"", "\""));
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

    static boolean verify(String canonicalJson, String signature, String publicKeyBase64) {
        try {
            PublicKey key = KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)));
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(canonicalJson.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getUrlDecoder().decode(signature));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    @Command(name = "verify", description = {
            "Verify a signed receipt against the gateway's published keys (/.well-known/aether-receipt-keys).",
            "Accepts the X-Aether-Receipt header value or the decoded receipt JSON. Needs no admin key.",
            "Exit 0 when the signature is valid, 1 when it is not or the signing key is unknown, 2 when the input is not a receipt."})
    static final class Verify extends Leaf {

        @Parameters(paramLabel = "RECEIPT", description = "X-Aether-Receipt header value, or the receipt JSON.")
        String input;

        @Override
        protected int execute(Context context) {
            JsonNode receipt = decode(input).filter(node -> node.path("signature").isString() && node.path("signing_key_id").isString())
                    .orElseThrow(() -> new CliException("MALFORMED_RECEIPT", "The input is not a signed Aether receipt",
                            "Pass the X-Aether-Receipt header value exactly as the gateway sent it", CliException.USAGE));
            String keyId = receipt.get("signing_key_id").asString();
            JsonNode keys = new AdminClient(context.settings().url(), null).get("/.well-known/aether-receipt-keys").path("keys");
            String publicKey = StreamSupport.stream(keys.spliterator(), false)
                    .filter(key -> keyId.equals(Json.text(key, "key_id")))
                    .map(key -> Json.text(key, "public_key"))
                    .findFirst()
                    .orElseThrow(() -> new CliException("UNKNOWN_SIGNING_KEY",
                            "The gateway does not publish signing key '" + keyId + "'",
                            "Check --url points at the gateway that issued the receipt", CliException.DOMAIN_FAILURE));
            if (!verify(canonical(receipt), receipt.get("signature").asString(), publicKey)) {
                throw new CliException("INVALID_SIGNATURE", "The receipt's signature does not match its contents",
                        "Treat the receipt as altered; request a fresh one from the gateway", CliException.DOMAIN_FAILURE);
            }
            String receiptId = Json.text(receipt, "receipt_id");
            context.output().result(Output.Result.of(
                    Json.object().put("valid", true).put("receipt_id", receiptId).put("signing_key_id", keyId),
                    Table.of(List.of("RECEIPT_ID", "SIGNING_KEY", "STATUS"), List.of(List.of(receiptId, keyId, "valid")))));
            return 0;
        }
    }
}
