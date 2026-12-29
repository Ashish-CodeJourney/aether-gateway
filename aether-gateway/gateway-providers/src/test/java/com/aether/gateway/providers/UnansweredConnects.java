package com.aether.gateway.providers;

import org.opentest4j.TestAbortedException;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * An address where a connection attempt is never answered,
 * which is what a firewall that drops packets looks like from the
 * gateway. No single way of getting one works on every operating system
 * and network, so several are tried, and each is used only after a
 * connection attempt to it has really gone unanswered:
 *
 * <ol>
 *   <li>a listening socket that never accepts, with its queue of pending
 *       connections filled: Linux and macOS ignore further attempts,
 *       others refuse them;</li>
 *   <li>addresses reserved for documentation, which no network routes:
 *       most drop the attempt, some answer that there is no route.</li>
 * </ol>
 *
 * Where none works the tests that need one fail in CI, where a skipped
 * row would go unnoticed, and are skipped with this reason elsewhere.
 */
final class UnansweredConnects implements AutoCloseable {

    private static final int PROBE_TIMEOUT_MILLIS = 250;
    private static final int MOST_CONNECTIONS_TO_TRY = 64;

    interface Closing {
        void close() throws IOException;
    }

    record Address(String host, int port, Closing closing) {

        private void close() {
            try {
                closing.close();
            } catch (IOException ignored) {
                // nothing left to free
            }
        }

        private boolean leavesAConnectionAttemptUnanswered() {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(host, port), PROBE_TIMEOUT_MILLIS);
                return false;
            } catch (SocketTimeoutException unanswered) {
                return true;
            } catch (IOException refusedOrNoRoute) {
                return false;
            }
        }
    }

    /** One way of getting such an address. Whether it worked is checked afterwards. */
    interface Way {
        Optional<Address> open();
    }

    static final Way FULL_LISTEN_QUEUE = UnansweredConnects::fullListenQueue;
    static final Way UNROUTED_ADDRESSES = () -> Stream.of("192.0.2.1", "198.51.100.1", "203.0.113.1")
            .map(host -> new Address(host, 81, () -> { }))
            .filter(Address::leavesAConnectionAttemptUnanswered)
            .findFirst();

    private final Address address;

    private UnansweredConnects(Address address) {
        this.address = address;
    }

    static UnansweredConnects orElseFailInCi() {
        return firstOf(List.of(FULL_LISTEN_QUEUE, UNROUTED_ADDRESSES), System.getenv("CI") != null);
    }

    static UnansweredConnects firstOf(List<Way> ways, boolean inCi) {
        for (Way way : ways) {
            Optional<Address> opened = way.open();
            if (opened.filter(Address::leavesAConnectionAttemptUnanswered).isPresent()) {
                return new UnansweredConnects(opened.get());
            }
            opened.ifPresent(Address::close);
        }
        String reason = "No address was found on this machine where an attempt to connect goes unanswered,"
                + " so the connect limit cannot be tested here";
        if (inCi) {
            throw new AssertionError(reason);
        }
        throw new TestAbortedException(reason);
    }

    private static Optional<Address> fullListenQueue() {
        List<Socket> queued = new ArrayList<>();
        try {
            ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            Address address = new Address("127.0.0.1", listener.getLocalPort(), () -> {
                for (Socket socket : queued) {
                    socket.close();
                }
                listener.close();
            });
            for (int attempt = 0; attempt < MOST_CONNECTIONS_TO_TRY; attempt++) {
                Socket socket = new Socket();
                queued.add(socket);
                try {
                    socket.connect(new InetSocketAddress(address.host(), address.port()), PROBE_TIMEOUT_MILLIS);
                } catch (IOException unansweredOrRefused) {
                    break;
                }
            }
            return Optional.of(address);
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    String baseUrl() {
        return "http://" + address.host() + ":" + address.port();
    }

    @Override
    public void close() {
        address.close();
    }
}
