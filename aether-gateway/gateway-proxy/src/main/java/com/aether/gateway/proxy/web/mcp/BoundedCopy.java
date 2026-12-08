package com.aether.gateway.proxy.web.mcp;

import org.springframework.core.io.buffer.DataBuffer;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

final class BoundedCopy {

    private static final int LIMIT = 1024 * 1024;

    private final ByteArrayOutputStream copy = new ByteArrayOutputStream();

    synchronized void append(DataBuffer buffer) {
        try (DataBuffer.ByteBufferIterator buffers = buffer.readableByteBuffers()) {
            buffers.forEachRemaining(this::append);
        }
    }

    private void append(ByteBuffer view) {
        int length = Math.min(view.remaining(), LIMIT - copy.size());
        byte[] bytes = new byte[Math.max(0, length)];
        view.get(bytes);
        copy.writeBytes(bytes);
    }

    synchronized byte[] bytes() {
        return copy.toByteArray();
    }
}
