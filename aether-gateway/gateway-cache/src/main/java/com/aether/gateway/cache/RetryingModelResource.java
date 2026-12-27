package com.aether.gateway.cache;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import org.springframework.core.io.UrlResource;

/**
 * A model or tokenizer file fetched over HTTP(S). Transport failures
 * (I/O errors, timeouts, a truncated body, 408, 429 and 5xx) are retried
 * with exponential backoff; any other status fails at once, and so does a
 * body longer than the caller said to expect.
 */
public class RetryingModelResource extends UrlResource {

    public record RetryPolicy(int attempts, Duration firstBackoff, Duration connectTimeout, Duration readTimeout) {
        public static final RetryPolicy DEFAULT =
                new RetryPolicy(4, Duration.ofSeconds(1), Duration.ofSeconds(10), Duration.ofSeconds(30));
    }

    /** The body is longer than the size the caller pinned; the download stops there and is not retried. */
    static final class TooLargeException extends IOException {
        TooLargeException(String message) {
            super(message);
        }
    }

    private final RetryPolicy policy;
    private final long maxBytes;

    public RetryingModelResource(String url) throws MalformedURLException {
        this(url, RetryPolicy.DEFAULT);
    }

    public RetryingModelResource(String url, RetryPolicy policy) throws MalformedURLException {
        this(url, policy, Long.MAX_VALUE);
    }

    /** A download that is abandoned, and not retried, once it is longer than {@code maxBytes}. */
    public RetryingModelResource(String url, RetryPolicy policy, long maxBytes) throws MalformedURLException {
        super(url);
        this.policy = policy;
        this.maxBytes = maxBytes;
    }

    @Override
    public InputStream getInputStream() throws IOException {
        Duration backoff = policy.firstBackoff();
        for (int attempt = 1; ; attempt++) {
            try {
                return download();
            } catch (TooLargeException e) {
                throw e;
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
            if (expected > maxBytes) {
                throw new TooLargeException(getURL() + " is " + expected + " bytes, more than the " + maxBytes + " expected");
            }
            try (InputStream body = connection.getInputStream(); OutputStream out = Files.newOutputStream(file)) {
                long received = copy(body, out);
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

    private long copy(InputStream body, OutputStream out) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long received = 0;
        for (int read = body.read(buffer); read >= 0; read = body.read(buffer)) {
            received += read;
            if (received > maxBytes) {
                throw new TooLargeException(getURL() + " is longer than the " + maxBytes + " bytes expected");
            }
            out.write(buffer, 0, read);
        }
        return received;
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
