package com.aether.gateway.quota;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Stands between a client and Redis. Commands always reach Redis; its
 * answers can be {@linkplain #holdAnswers() held back}, and then either
 * delivered late or lost with the connection.
 */
final class AnswerLosingProxy implements AutoCloseable {

    private final ServerSocket server;
    private final String redisHost;
    private final int redisPort;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition released = lock.newCondition();
    private boolean holding;
    private volatile boolean cutOff;

    AnswerLosingProxy(String redisHost, int redisPort) {
        this.redisHost = redisHost;
        this.redisPort = redisPort;
        try {
            server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Thread.ofVirtual().start(this::accept);
    }

    int port() {
        return server.getLocalPort();
    }

    void holdAnswers() {
        holding(true);
    }

    void deliverAnswers() {
        holding(false);
    }

    /** Whatever was held back is lost; clients may connect again. */
    void loseAnswers() {
        List<Socket> connected = List.copyOf(sockets);
        connected.forEach(AnswerLosingProxy::closeQuietly);
        sockets.removeAll(connected);
        holding(false);
    }

    /** From now on nothing reaches Redis, until {@link #reconnect()}. What was held back is lost. */
    void cutOff() {
        cutOff = true;
        loseAnswers();
    }

    void reconnect() {
        cutOff = false;
    }

    private void holding(boolean value) {
        lock.lock();
        try {
            holding = value;
            released.signalAll();
        } finally {
            lock.unlock();
        }
    }

    private void accept() {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                if (cutOff) {
                    client.close();
                    continue;
                }
                Socket redis = new Socket(redisHost, redisPort);
                sockets.addAll(List.of(client, redis));
                Thread.ofVirtual().start(() -> pump(client, redis, false));
                Thread.ofVirtual().start(() -> pump(redis, client, true));
            } catch (IOException closed) {
                return;
            }
        }
    }

    private void pump(Socket from, Socket to, boolean answers) {
        byte[] buffer = new byte[8192];
        try (from; to; InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
            for (int read = in.read(buffer); read >= 0; read = in.read(buffer)) {
                if (answers) {
                    awaitDelivery();
                }
                out.write(buffer, 0, read);
                out.flush();
            }
        } catch (IOException | InterruptedException over) {
            // The connection has ended.
        }
    }

    private void awaitDelivery() throws InterruptedException {
        lock.lock();
        try {
            while (holding) {
                released.await();
            }
        } finally {
            lock.unlock();
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Closed is closed.
        }
    }

    @Override
    public void close() throws IOException {
        server.close();
        loseAnswers();
    }
}
