package com.aether.gateway.providers;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * An address where a connection attempt is never answered (issue #193),
 * which is what a firewall that drops packets looks like from the
 * gateway. It is a listening socket that never accepts, with its queue
 * of pending connections filled: the kernel then ignores further
 * connection attempts instead of refusing them. Not every operating
 * system behaves that way, so {@link #open()} is empty where it does not.
 */
final class UnansweredConnects implements AutoCloseable {

    private static final int PROBE_TIMEOUT_MILLIS = 250;
    private static final int MOST_CONNECTIONS_TO_TRY = 64;

    private final ServerSocket listener;
    private final List<Socket> queued;

    private UnansweredConnects(ServerSocket listener, List<Socket> queued) {
        this.listener = listener;
        this.queued = queued;
    }

    static Optional<UnansweredConnects> open() {
        try {
            ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            List<Socket> queued = new ArrayList<>();
            UnansweredConnects candidate = new UnansweredConnects(listener, queued);
            for (int attempt = 0; attempt < MOST_CONNECTIONS_TO_TRY; attempt++) {
                Socket socket = new Socket();
                queued.add(socket);
                try {
                    socket.connect(new InetSocketAddress(listener.getInetAddress(), listener.getLocalPort()), PROBE_TIMEOUT_MILLIS);
                } catch (SocketTimeoutException unanswered) {
                    return Optional.of(candidate);
                } catch (IOException refused) {
                    break;
                }
            }
            candidate.close();
            return Optional.empty();
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    String baseUrl() {
        return "http://127.0.0.1:" + listener.getLocalPort();
    }

    @Override
    public void close() {
        queued.forEach(socket -> {
            try {
                socket.close();
            } catch (IOException ignored) {
                // already gone
            }
        });
        try {
            listener.close();
        } catch (IOException ignored) {
            // nothing left to free
        }
    }
}
