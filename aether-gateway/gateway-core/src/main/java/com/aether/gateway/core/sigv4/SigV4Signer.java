package com.aether.gateway.core.sigv4;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

public final class SigV4Signer {

    private static final String ALGORITHM = "AWS4-HMAC-SHA256";
    private static final DateTimeFormatter AMZ_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter SCOPE_DATE = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final String UNRESERVED = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~";

    private SigV4Signer() {
    }

    public static Map<String, String> sign(SigV4Request request, AwsCredentials credentials, SigV4Scope scope, Instant now) {
        String token = credentials.temporary() ? credentials.sessionToken() : null;
        String canonical = canonicalRequest(request, now, token);
        String signature = hex(hmac(signingKey(credentials.secretAccessKey(), now, scope), stringToSign(canonical, scope, now)));
        String authorization = ALGORITHM + " Credential=" + credentials.accessKeyId() + "/" + credentialScope(scope, now)
                + ", SignedHeaders=" + signedHeaderNames(canonicalHeaders(request, now, token))
                + ", Signature=" + signature;
        Map<String, String> signed = new LinkedHashMap<>();
        signed.put("X-Amz-Date", AMZ_DATE.format(now));
        if (token != null) {
            signed.put("X-Amz-Security-Token", token);
        }
        signed.put("Authorization", authorization);
        return Map.copyOf(signed);
    }

    static String canonicalRequest(SigV4Request request, Instant now, String sessionToken) {
        Map<String, String> headers = canonicalHeaders(request, now, sessionToken);
        String headerLines = headers.entrySet().stream()
                .map(e -> e.getKey() + ":" + e.getValue() + "\n")
                .collect(Collectors.joining());
        return String.join("\n",
                request.method(),
                canonicalPath(request.encodedPath()),
                canonicalQuery(request.query()),
                headerLines,
                signedHeaderNames(headers),
                hex(sha256(request.body())));
    }

    static String stringToSign(String canonicalRequest, SigV4Scope scope, Instant now) {
        return String.join("\n",
                ALGORITHM,
                AMZ_DATE.format(now),
                credentialScope(scope, now),
                hex(sha256(canonicalRequest.getBytes(StandardCharsets.UTF_8))));
    }

    static byte[] signingKey(String secretAccessKey, Instant now, SigV4Scope scope) {
        byte[] dateKey = hmac(("AWS4" + secretAccessKey).getBytes(StandardCharsets.UTF_8), SCOPE_DATE.format(now));
        byte[] regionKey = hmac(dateKey, scope.region());
        byte[] serviceKey = hmac(regionKey, scope.service());
        return hmac(serviceKey, "aws4_request");
    }

    private static String credentialScope(SigV4Scope scope, Instant now) {
        return SCOPE_DATE.format(now) + "/" + scope.region() + "/" + scope.service() + "/aws4_request";
    }

    private static Map<String, String> canonicalHeaders(SigV4Request request, Instant now, String sessionToken) {
        Map<String, String> headers = new TreeMap<>();
        request.headers().forEach((name, value) -> headers.put(name.toLowerCase(), value.strip().replaceAll("\\s+", " ")));
        headers.put("host", request.host());
        headers.put("x-amz-date", AMZ_DATE.format(now));
        if (sessionToken != null) {
            headers.put("x-amz-security-token", sessionToken);
        }
        return headers;
    }

    private static String signedHeaderNames(Map<String, String> canonicalHeaders) {
        return String.join(";", canonicalHeaders.keySet());
    }

    private static String canonicalPath(String encodedPath) {
        if (encodedPath.isEmpty()) {
            return "/";
        }
        return Arrays.stream(encodedPath.split("/", -1))
                .map(SigV4Signer::uriEncode)
                .collect(Collectors.joining("/"));
    }

    private static String canonicalQuery(String query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        return Arrays.stream(query.split("&"))
                .map(pair -> pair.split("=", 2))
                .map(parts -> Map.entry(uriEncode(parts[0]), parts.length > 1 ? uriEncode(parts[1]) : ""))
                .sorted(Map.Entry.<String, String>comparingByKey().thenComparing(Map.Entry.comparingByValue()))
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"));
    }

    public static String uriEncode(String value) {
        StringBuilder encoded = new StringBuilder();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            char c = (char) (b & 0xFF);
            if (UNRESERVED.indexOf(c) >= 0) {
                encoded.append(c);
            } else {
                encoded.append('%').append(HexFormat.of().withUpperCase().toHexDigits(b));
            }
        }
        return encoded.toString();
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
