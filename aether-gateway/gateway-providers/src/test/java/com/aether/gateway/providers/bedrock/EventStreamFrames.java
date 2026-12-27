package com.aether.gateway.providers.bedrock;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.zip.CRC32;

public final class EventStreamFrames {

    private EventStreamFrames() {
    }

    public static byte[] frame(Map<String, String> headers, byte[] payload) {
        var headerBytes = new ByteArrayOutputStream();
        headers.forEach((name, value) -> {
            byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);
            byte[] valueBytes = value.getBytes(StandardCharsets.UTF_8);
            headerBytes.write(nameBytes.length);
            headerBytes.writeBytes(nameBytes);
            headerBytes.write(7);
            headerBytes.write(valueBytes.length >> 8);
            headerBytes.write(valueBytes.length & 0xFF);
            headerBytes.writeBytes(valueBytes);
        });
        return frame(headerBytes.toByteArray(), payload);
    }

    public static byte[] frame(byte[] encodedHeaders, byte[] payload) {
        int total = 12 + encodedHeaders.length + payload.length + 4;
        ByteBuffer buffer = ByteBuffer.allocate(total);
        buffer.putInt(total);
        buffer.putInt(encodedHeaders.length);
        buffer.putInt((int) crc(buffer.array(), 0, 8));
        buffer.put(encodedHeaders);
        buffer.put(payload);
        buffer.putInt((int) crc(buffer.array(), 0, total - 4));
        return buffer.array();
    }

    public static byte[] chunk(String anthropicEventJson) {
        String base64 = Base64.getEncoder().encodeToString(anthropicEventJson.getBytes(StandardCharsets.UTF_8));
        return frame(
                Map.of(":message-type", "event", ":event-type", "chunk", ":content-type", "application/json"),
                ("{\"bytes\":\"" + base64 + "\",\"p\":\"abcdefgh\"}").getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] event(String eventType, String json) {
        return frame(
                Map.of(":message-type", "event", ":event-type", eventType, ":content-type", "application/json"),
                json.getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] exception(String exceptionType, String message) {
        return frame(
                Map.of(":message-type", "exception", ":exception-type", exceptionType, ":content-type", "application/json"),
                ("{\"message\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8));
    }

    public static byte[] concat(byte[]... frames) {
        var out = new ByteArrayOutputStream();
        for (byte[] frame : frames) {
            out.writeBytes(frame);
        }
        return out.toByteArray();
    }

    private static long crc(byte[] bytes, int offset, int length) {
        CRC32 crc = new CRC32();
        crc.update(bytes, offset, length);
        return crc.getValue();
    }
}
