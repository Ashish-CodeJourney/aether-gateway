package com.aether.gateway.core.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public record ToolCallFingerprint(String functionName, String argumentsHash) {

    public static ToolCallFingerprint of(String functionName, String canonicalArgumentsJson) {
        return new ToolCallFingerprint(functionName, sha256(canonicalArgumentsJson));
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required by every Java platform", e);
        }
    }
}
