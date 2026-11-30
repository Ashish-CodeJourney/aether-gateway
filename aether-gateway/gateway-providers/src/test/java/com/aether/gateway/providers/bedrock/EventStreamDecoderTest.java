package com.aether.gateway.providers.bedrock;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EventStreamDecoderTest {

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void decodesTheStringHeadersAndPayloadOfOneCompleteMessage() {
        byte[] frame = EventStreamFrames.frame(Map.of(":event-type", "chunk", ":message-type", "event"), utf8("{\"a\":1}"));

        var result = EventStreamDecoder.decode(frame);

        assertThat(result.messages()).hasSize(1);
        var message = result.messages().getFirst();
        assertThat(message.headers()).containsExactlyInAnyOrderEntriesOf(Map.of(":event-type", "chunk", ":message-type", "event"));
        assertThat(new String(message.payload(), StandardCharsets.UTF_8)).isEqualTo("{\"a\":1}");
        assertThat(result.remainder()).isEmpty();
    }

    @Test
    void decodesEveryMessageInABufferHoldingSeveral() {
        byte[] buffer = EventStreamFrames.concat(
                EventStreamFrames.frame(Map.of("n", "1"), utf8("one")),
                EventStreamFrames.frame(Map.of("n", "2"), utf8("two")));

        var result = EventStreamDecoder.decode(buffer);

        assertThat(result.messages()).extracting(m -> new String(m.payload(), StandardCharsets.UTF_8)).containsExactly("one", "two");
        assertThat(result.remainder()).isEmpty();
    }

    @Test
    void keepsAPartialTrailingMessageAsTheRemainderUntilTheRestArrives() {
        byte[] first = EventStreamFrames.frame(Map.of("n", "1"), utf8("one"));
        byte[] second = EventStreamFrames.frame(Map.of("n", "2"), utf8("two"));
        byte[] buffer = EventStreamFrames.concat(first, Arrays.copyOf(second, 20));

        var partial = EventStreamDecoder.decode(buffer);

        assertThat(partial.messages()).hasSize(1);
        assertThat(partial.remainder()).isEqualTo(Arrays.copyOf(second, 20));

        var completed = EventStreamDecoder.decode(EventStreamFrames.concat(partial.remainder(), Arrays.copyOfRange(second, 20, second.length)));

        assertThat(completed.messages()).extracting(m -> new String(m.payload(), StandardCharsets.UTF_8)).containsExactly("two");
        assertThat(completed.remainder()).isEmpty();
    }

    @Test
    void waitsForMoreBytesWhenEvenThePreludeIsIncomplete() {
        byte[] frame = EventStreamFrames.frame(Map.of("n", "1"), utf8("one"));

        var result = EventStreamDecoder.decode(Arrays.copyOf(frame, 3));

        assertThat(result.messages()).isEmpty();
        assertThat(result.remainder()).hasSize(3);
    }

    @Test
    void rejectsAMessageWhosePayloadWasCorruptedInTransit() {
        byte[] frame = EventStreamFrames.frame(Map.of("n", "1"), utf8("one"));
        frame[frame.length - 6] ^= 0x01;

        assertThatThrownBy(() -> EventStreamDecoder.decode(frame))
                .isInstanceOf(EventStreamDecoder.MalformedEventStreamException.class)
                .hasMessageContaining("message CRC");
    }

    @Test
    void rejectsAMessageWhosePreludeWasCorruptedInTransit() {
        byte[] frame = EventStreamFrames.frame(Map.of("n", "1"), utf8("one"));
        frame[8] ^= 0x01;

        assertThatThrownBy(() -> EventStreamDecoder.decode(frame))
                .isInstanceOf(EventStreamDecoder.MalformedEventStreamException.class)
                .hasMessageContaining("prelude CRC");
    }

    @Test
    void skipsNonStringHeaderValuesWithoutLosingTheHeadersAfterThem() {
        var headers = new ByteArrayOutputStream();
        writeName(headers, "flag");
        headers.write(0);
        writeName(headers, "count");
        headers.write(4);
        headers.writeBytes(new byte[]{0, 0, 0, 9});
        writeName(headers, "stamp");
        headers.write(8);
        headers.writeBytes(new byte[8]);
        writeName(headers, "id");
        headers.write(9);
        headers.writeBytes(new byte[]{0, 0, 0, 0, 0, 0, 0, 0, 3, 0x61, 0x62, 0x63, 7, 0, 1, 0x7A});
        writeName(headers, "blob");
        headers.write(6);
        headers.writeBytes(new byte[]{0, 3, 1, 2, 3});
        writeName(headers, "small");
        headers.write(2);
        headers.write(1);
        writeName(headers, "short");
        headers.write(3);
        headers.writeBytes(new byte[2]);
        writeName(headers, "long");
        headers.write(5);
        headers.writeBytes(new byte[8]);
        writeName(headers, ":event-type");
        headers.write(7);
        headers.writeBytes(new byte[]{0, 5});
        headers.writeBytes(utf8("chunk"));

        var result = EventStreamDecoder.decode(EventStreamFrames.frame(headers.toByteArray(), utf8("x")));

        assertThat(result.messages().getFirst().headers()).containsExactly(Map.entry(":event-type", "chunk"));
        assertThat(new String(result.messages().getFirst().payload(), StandardCharsets.UTF_8)).isEqualTo("x");
    }

    @Test
    void rejectsAHeaderOfAnUnknownValueType() {
        var headers = new ByteArrayOutputStream();
        writeName(headers, "odd");
        headers.write(42);

        assertThatThrownBy(() -> EventStreamDecoder.decode(EventStreamFrames.frame(headers.toByteArray(), utf8("x"))))
                .isInstanceOf(EventStreamDecoder.MalformedEventStreamException.class)
                .hasMessageContaining("header type 42");
    }

    private static void writeName(ByteArrayOutputStream out, String name) {
        out.write(name.length());
        out.writeBytes(utf8(name));
    }
}
