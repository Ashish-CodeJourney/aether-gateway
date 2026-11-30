package com.aether.gateway.providers.bedrock;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;

public final class EventStreamDecoder {

    private static final int PRELUDE_LENGTH = 12;
    private static final int TRAILER_LENGTH = 4;
    private static final int STRING_TYPE = 7;

    private EventStreamDecoder() {
    }

    public record Message(Map<String, String> headers, byte[] payload) {

        public Message {
            headers = Map.copyOf(headers);
            payload = payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }
    }

    public record Result(List<Message> messages, byte[] remainder) {

        public Result {
            messages = List.copyOf(messages);
            remainder = remainder.clone();
        }

        @Override
        public byte[] remainder() {
            return remainder.clone();
        }
    }

    public static final class MalformedEventStreamException extends RuntimeException {

        public MalformedEventStreamException(String message) {
            super(message);
        }
    }

    public static Result decode(byte[] buffered) {
        List<Message> messages = new ArrayList<>();
        int offset = 0;
        while (buffered.length - offset >= PRELUDE_LENGTH) {
            ByteBuffer prelude = ByteBuffer.wrap(buffered, offset, PRELUDE_LENGTH);
            int totalLength = prelude.getInt();
            int headersLength = prelude.getInt();
            int preludeCrc = prelude.getInt();
            requireCrc(buffered, offset, 8, preludeCrc, "prelude CRC");
            if (buffered.length - offset < totalLength) {
                break;
            }
            int messageCrc = ByteBuffer.wrap(buffered, offset + totalLength - TRAILER_LENGTH, TRAILER_LENGTH).getInt();
            requireCrc(buffered, offset, totalLength - TRAILER_LENGTH, messageCrc, "message CRC");
            int headersStart = offset + PRELUDE_LENGTH;
            int payloadStart = headersStart + headersLength;
            int payloadEnd = offset + totalLength - TRAILER_LENGTH;
            messages.add(new Message(
                    headers(ByteBuffer.wrap(buffered, headersStart, headersLength)),
                    Arrays.copyOfRange(buffered, payloadStart, payloadEnd)));
            offset += totalLength;
        }
        return new Result(messages, Arrays.copyOfRange(buffered, offset, buffered.length));
    }

    private static void requireCrc(byte[] bytes, int offset, int length, int expected, String what) {
        CRC32 crc = new CRC32();
        crc.update(bytes, offset, length);
        if ((int) crc.getValue() != expected) {
            throw new MalformedEventStreamException("event stream " + what + " mismatch");
        }
    }

    private static Map<String, String> headers(ByteBuffer buffer) {
        Map<String, String> headers = new LinkedHashMap<>();
        while (buffer.hasRemaining()) {
            String name = new String(take(buffer, Byte.toUnsignedInt(buffer.get())), StandardCharsets.UTF_8);
            int type = buffer.get();
            if (type == STRING_TYPE) {
                headers.put(name, new String(take(buffer, Short.toUnsignedInt(buffer.getShort())), StandardCharsets.UTF_8));
            } else {
                skipValue(buffer, type);
            }
        }
        return headers;
    }

    private static void skipValue(ByteBuffer buffer, int type) {
        int length = switch (type) {
            case 0, 1 -> 0;
            case 2 -> 1;
            case 3 -> 2;
            case 4 -> 4;
            case 5, 8 -> 8;
            case 6 -> Short.toUnsignedInt(buffer.getShort());
            case 9 -> 16;
            default -> throw new MalformedEventStreamException("unknown event stream header type " + type);
        };
        buffer.position(buffer.position() + length);
    }

    private static byte[] take(ByteBuffer buffer, int length) {
        byte[] bytes = new byte[length];
        buffer.get(bytes);
        return bytes;
    }
}
