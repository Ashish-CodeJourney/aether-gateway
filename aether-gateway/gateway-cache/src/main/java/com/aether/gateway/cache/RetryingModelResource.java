package com.aether.gateway.cache;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import org.springframework.core.io.UrlResource;

/**
 * A model or tokenizer file fetched over HTTP(S). Transport failures
 * (I/O errors, timeouts, a truncated body, 408, 429 and 5xx) are retried
 * with exponential backoff; any other status fails at once. Behind Spring
 * AI's resource cache it is only read when the file is not cached yet.
 */
public class RetryingModelResource extends UrlResource {

    public record RetryPolicy(int attempts, Duration firstBackoff, Duration connectTimeout, Duration readTimeout) {
        public static final RetryPolicy DEFAULT =
                new RetryPolicy(4, Duration.ofSeconds(1), Duration.ofSeconds(10), Duration.ofSeconds(30));
    }

    private final RetryPolicy policy;

    public RetryingModelResource(String url) throws MalformedURLException {
        this(url, RetryPolicy.DEFAULT);
    }

    public RetryingModelResource(String url, RetryPolicy policy) throws MalformedURLException {
        super(url);
        this.policy = policy;
    }

    @Override
    public InputStream getInputStream() throws IOException {
        Duration backoff = policy.firstBackoff();
        for (int attempt = 1; ; attempt++) {
            try {
                return download();
            } catch (PermanentFailure e) {
                throw new IOException("Could not download " + getURL() + ": " + e.getMessage() + " (not retried)", e);
            } catch (IOException e) {
                if (attempt >= policy.attempts()) {
                    throw new IOException(
                            "Could not download " + getURL() + " after " + attempt + " attempts: " + e.getMessage(), e);
                }
                pause(backoff);
                backoff = backoff.multipliedBy(2);
            }
        }
    }

    private InputStream download() throws IOException {
        HttpURLConnection connection = (HttpURLConnection) getURL().openConnection();
        connection.setConnectTimeout(Math.toIntExact(policy.connectTimeout().toMillis()));
        connection.setReadTimeout(Math.toIntExact(policy.readTimeout().toMillis()));
        Path file = Files.createTempFile("aether-model-", ".download");
        boolean complete = false;
        try {
            int status = connection.getResponseCode();
            if (status == 408 || status == 429 || status >= 500) {
                throw new IOException("HTTP " + status);
            }
            if (status != HttpURLConnection.HTTP_OK) {
                throw new PermanentFailure("HTTP " + status);
            }
            long expected = connection.getContentLengthLong();
            try (InputStream body = connection.getInputStream()) {
                long received = Files.copy(body, file, StandardCopyOption.REPLACE_EXISTING);
                if (expected >= 0 && received != expected) {
                    throw new IOException("received " + received + " of " + expected + " bytes");
                }
            }
            InputStream downloaded = Files.newInputStream(file, StandardOpenOption.DELETE_ON_CLOSE);
            complete = true;
            return downloaded;
        } finally {
            if (!complete) {
                connection.disconnect();
                Files.deleteIfExists(file);
            }
        }
    }

    private static void pause(Duration backoff) throws InterruptedIOException {
        try {
            Thread.sleep(backoff);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted while waiting to retry a download");
        }
    }

    private static final class PermanentFailure extends IOException {
        PermanentFailure(String message) {
            super(message);
        }
    }
}
