package com.aether.gateway.observability.alerting;

import java.io.IOException;
import java.net.URI;

public interface WebhookTransport {

    int post(URI url, String json) throws IOException, InterruptedException;
}
