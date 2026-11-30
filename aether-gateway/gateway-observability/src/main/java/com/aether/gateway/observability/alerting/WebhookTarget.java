package com.aether.gateway.observability.alerting;

import java.net.URI;

public record WebhookTarget(URI url, Format format) {

    public enum Format {
        GENERIC,
        SLACK
    }
}
