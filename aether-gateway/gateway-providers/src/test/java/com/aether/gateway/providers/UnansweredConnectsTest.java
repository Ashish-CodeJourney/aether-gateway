package com.aether.gateway.providers;

import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The rows that need a connection attempt nobody answers run wherever one can be had, and are never dropped unseen in CI. */
class UnansweredConnectsTest {

    private static UnansweredConnects.Way refusing() {
        return () -> {
            try (ServerSocket closed = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                return Optional.of(new UnansweredConnects.Address("127.0.0.1", closed.getLocalPort(), () -> { }));
            } catch (IOException e) {
                return Optional.empty();
            }
        };
    }

    private static UnansweredConnects.Way accepting(AtomicBoolean closed) {
        return () -> {
            try {
                ServerSocket listener = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
                return Optional.of(new UnansweredConnects.Address("127.0.0.1", listener.getLocalPort(), () -> {
                    closed.set(true);
                    listener.close();
                }));
            } catch (IOException e) {
                return Optional.empty();
            }
        };
    }

    @Test
    void aConnectionToTheAddressThatWasFoundIsNeitherAcceptedNorRefused() throws IOException {
        try (UnansweredConnects unanswered = UnansweredConnects.orElseFailInCi(); Socket socket = new Socket()) {
            URI address = URI.create(unanswered.baseUrl());

            assertThatThrownBy(() -> socket.connect(new InetSocketAddress(address.getHost(), address.getPort()), 500))
                    .isInstanceOf(SocketTimeoutException.class);
        }
    }

    @Test
    void aWayThatDoesNotWorkOnThisMachineIsPassedOverForTheNext() {
        AtomicBoolean closed = new AtomicBoolean();

        try (UnansweredConnects unanswered = UnansweredConnects.firstOf(
                List.of(refusing(), accepting(closed), UnansweredConnects.FULL_LISTEN_QUEUE, UnansweredConnects.UNROUTED_ADDRESSES), true)) {
            assertThat(unanswered.baseUrl()).startsWith("http://");
        }
        assertThat(closed).as("what a rejected way had opened is closed").isTrue();
    }

    @Test
    void whenNoWayWorksTheRowsFailInCiInsteadOfBeingSkipped() {
        assertThatThrownBy(() -> UnansweredConnects.firstOf(List.of(refusing()), true))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("connect");
    }

    @Test
    void whenNoWayWorksOnADevelopersMachineTheRowsAreReportedAsSkipped() {
        assertThatThrownBy(() -> UnansweredConnects.firstOf(List.of(refusing()), false))
                .isInstanceOf(TestAbortedException.class)
                .hasMessageContaining("connect");
    }
}
