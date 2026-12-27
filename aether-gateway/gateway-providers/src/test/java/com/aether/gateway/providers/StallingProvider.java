package com.aether.gateway.providers;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

/**
 * A provider that goes silent (issue #193). It accepts every connection,
 * reads the request, writes a fixed opening of a response - nothing, the
 * headers, or the headers and a first chunk - and then says nothing more
 * and keeps the connection open. Closing it frees every socket at once,
 * so a test waits only for the limit under test.
 */
final class StallingProvider implements AutoCloseable {

    private final ServerSocket listener;
    private final byte[] opening;
    private final IntFunction<Duration> waitBeforeAnswering;
    private final List<Socket> connections = new CopyOnWriteArrayList<>();
    private final AtomicInteger served = new AtomicInteger();
    private final AtomicInteger closedByClient = new AtomicInteger();

    private StallingProvider(byte[] opening) {
        this(opening, connection -> Duration.ZERO);
    }

    private StallingProvider(byte[] opening, IntFunction<Duration> waitBeforeAnswering) {
        this.opening = opening;
        this.waitBeforeAnswering = waitBeforeAnswering;
        try {
            this.listener = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.ofVirtual().name("stalling-provider-accept").start(this::acceptForever);
    }

    /** Accepts and reads the request, then never answers. */
    static StallingProvider thatNeverAnswers() {
        return new StallingProvider(new byte[0]);
    }

    /** Answers 200 with these headers and a declared body that never arrives. */
    static StallingProvider thatStallsAfterTheHeaders(String contentType) {
        return new StallingProvider(ascii("HTTP/1.1 200 OK\r\nContent-Type: " + contentType + "\r\nContent-Length: 4096\r\n\r\n"));
    }

    /** Answers 200 and starts a chunked stream in which no chunk ever arrives. */
    static StallingProvider thatStallsBeforeTheFirstChunk(String contentType) {
        return new StallingProvider(streamOpening(contentType));
    }

    /** Answers 200, streams this one chunk and then goes silent without ending the stream. */
    static StallingProvider thatStallsAfter(String contentType, byte[] firstChunk) {
        byte[] head = streamOpening(contentType);
        byte[] size = ascii(Integer.toHexString(firstChunk.length) + "\r\n");
        byte[] end = ascii("\r\n");
        byte[] all = new byte[head.length + size.length + firstChunk.length + end.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(size, 0, all, head.length, size.length);
        System.arraycopy(firstChunk, 0, all, head.length + size.length, firstChunk.length);
        System.arraycopy(end, 0, all, head.length + size.length + firstChunk.length, end.length);
        return new StallingProvider(all);
    }

    /**
     * Starts a chunked stream, in which no chunk ever arrives, about
     * {@code after} from the request: each connection in turn a
     * millisecond later than the one before, from {@code spreadMillis}
     * early to {@code spreadMillis} late, and round again.
     */
    static StallingProvider thatOpensItsStreamAround(String contentType, Duration after, int spreadMillis) {
        return new StallingProvider(streamOpening(contentType),
                connection -> after.plusMillis(connection % (2 * spreadMillis + 1) - spreadMillis));
    }

    /** Answers 500 with an empty JSON object, {@code after} this long, and goes silent. */
    static StallingProvider thatFailsAfter(Duration after) {
        return new StallingProvider(
                ascii("HTTP/1.1 500 Internal Server Error\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}"),
                connection -> after);
    }

    /** Streams this many chunks of this many bytes as fast as they are read, and ends the stream. */
    static StallingProvider thatStreams(String contentType, int chunks, int chunkSize) {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.writeBytes(streamOpening(contentType));
        byte[] chunk = new byte[chunkSize];
        Arrays.fill(chunk, (byte) 'x');
        for (int sent = 0; sent < chunks; sent++) {
            all.writeBytes(ascii(Integer.toHexString(chunkSize) + "\r\n"));
            all.writeBytes(chunk);
            all.writeBytes(ascii("\r\n"));
        }
        all.writeBytes(ascii("0\r\n\r\n"));
        return new StallingProvider(all.toByteArray());
    }

    String baseUrl() {
        return "http://127.0.0.1:" + listener.getLocalPort();
    }

    int connectionsAccepted() {
        return connections.size();
    }

    /** Connections the caller has closed or reset: a call that was really cancelled shows up here. */
    int connectionsClosedByTheCaller() {
        return closedByClient.get();
    }

    @Override
    public void close() {
        try {
            listener.close();
        } catch (IOException ignored) {
            // nothing left to free
        }
        connections.forEach(StallingProvider::closeQuietly);
    }

    private void acceptForever() {
        while (!listener.isClosed()) {
            try {
                Socket connection = listener.accept();
                connections.add(connection);
                Thread.ofVirtual().name("stalling-provider-connection").start(() -> serve(connection));
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket connection) {
        try {
            InputStream in = connection.getInputStream();
            readUntilEndOfHeaders(in);
            Duration wait = waitBeforeAnswering.apply(served.getAndIncrement());
            if (wait.isPositive()) {
                Thread.sleep(wait);
            }
            OutputStream out = connection.getOutputStream();
            out.write(opening);
            out.flush();
            while (in.read() != -1) {
                // the rest of the request, then silence until the caller gives up
            }
            closedByClient.incrementAndGet();
        } catch (IOException e) {
            if (!listener.isClosed()) {
                closedByClient.incrementAndGet();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void readUntilEndOfHeaders(InputStream in) throws IOException {
        int matched = 0;
        while (matched < 4) {
            int next = in.read();
            if (next == -1) {
                throw new IOException("the caller hung up before sending a request");
            }
            boolean expected = next == (matched % 2 == 0 ? '\r' : '\n');
            matched = expected ? matched + 1 : (next == '\r' ? 1 : 0);
        }
    }

    private static byte[] streamOpening(String contentType) {
        return ascii("HTTP/1.1 200 OK\r\nContent-Type: " + contentType + "\r\nTransfer-Encoding: chunked\r\n\r\n");
    }

    private static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // already gone
        }
    }
}
