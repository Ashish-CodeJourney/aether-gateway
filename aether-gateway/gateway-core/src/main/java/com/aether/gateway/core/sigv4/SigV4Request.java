package com.aether.gateway.core.sigv4;

import java.util.Map;

public record SigV4Request(String method, String host, String encodedPath, String query, Map<String, String> headers, byte[] body) {

    public SigV4Request {
        headers = Map.copyOf(headers);
        body = body.clone();
    }

    @Override
    public byte[] body() {
        return body.clone();
    }
}
