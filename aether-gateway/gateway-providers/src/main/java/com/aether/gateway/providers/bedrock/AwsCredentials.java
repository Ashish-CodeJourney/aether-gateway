package com.aether.gateway.providers.bedrock;

public record AwsCredentials(String accessKeyId, String secretAccessKey, String sessionToken) {

    public boolean temporary() {
        return sessionToken != null && !sessionToken.isBlank();
    }

    @Override
    public String toString() {
        return "AwsCredentials[accessKeyId=" + accessKeyId + ", secretAccessKey=****, sessionToken=" + (temporary() ? "****" : "none") + "]";
    }
}
