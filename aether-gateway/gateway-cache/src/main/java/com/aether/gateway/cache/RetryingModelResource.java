package com.aether.gateway.cache;

import java.net.MalformedURLException;
import java.time.Duration;
import org.springframework.core.io.UrlResource;

/** A model or tokenizer file fetched over HTTP. */
public class RetryingModelResource extends UrlResource {

    public record RetryPolicy(int attempts, Duration firstBackoff, Duration connectTimeout, Duration readTimeout) {
    }

    public RetryingModelResource(String url, RetryPolicy policy) throws MalformedURLException {
        super(url);
    }
}
