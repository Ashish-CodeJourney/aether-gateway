package com.aether.gateway.observability.audit;

public record AuditFile(String objectKey, byte[] body, String sha256, String previousSha256, int records) {

    public AuditFile {
        body = body.clone();
    }

    @Override
    public byte[] body() {
        return body.clone();
    }
}
