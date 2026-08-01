package dev.jcodeforge.bridge;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BridgeEventListenerTest {

    @Test
    void coalescesTextDeltasWithoutChangingContent() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BridgeCodec codec = new BridgeCodec();
        AtomicLong sequence = new AtomicLong();
        AtomicLong clock = new AtomicLong();
        BridgeEventListener listener = new BridgeEventListener(
                "s1",
                "p1",
                new BridgeEventWriter(new PrintStream(bytes, true, StandardCharsets.UTF_8), codec),
                sequence::incrementAndGet,
                null,
                true,
                clock::get,
                33_000_000L,
                512
        );

        for (int i = 0; i < 100; i++) {
            listener.onAssistantTextDelta("x");
        }
        listener.onAssistantTextComplete();

        List<BridgeEnvelope> events = decodeLines(codec, bytes);
        assertEquals(2, events.size(), "the first delta is immediate and the rest are coalesced");
        assertTrue(events.stream().allMatch(e -> BridgeProtocol.EV_STREAM_TEXT_DELTA.equals(e.type())));
        assertEquals("x".repeat(100), events.stream()
                .map(e -> e.payload().path(BridgeProtocol.FIELD_DELTA).asText())
                .reduce("", String::concat));
        assertEquals(List.of(1L, 2L), events.stream().map(BridgeEnvelope::sequence).toList());
    }

    @Test
    void flushesBeforeStreamKindAndToolBoundaries() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BridgeCodec codec = new BridgeCodec();
        AtomicLong sequence = new AtomicLong();
        BridgeEventListener listener = new BridgeEventListener(
                "s1",
                "p1",
                new BridgeEventWriter(new PrintStream(bytes, true, StandardCharsets.UTF_8), codec),
                sequence::incrementAndGet,
                null,
                true,
                () -> 0L,
                Long.MAX_VALUE,
                Integer.MAX_VALUE
        );

        listener.onAssistantThinkingDelta("think-");
        listener.onAssistantThinkingDelta("more");
        listener.onAssistantTextDelta("answer-");
        listener.onAssistantTextDelta("done");
        listener.onStatus("boundary");

        List<BridgeEnvelope> events = decodeLines(codec, bytes);
        assertEquals(List.of(
                BridgeProtocol.EV_STREAM_THINKING_DELTA,
                BridgeProtocol.EV_STREAM_THINKING_DELTA,
                BridgeProtocol.EV_STREAM_TEXT_DELTA,
                BridgeProtocol.EV_STREAM_TEXT_DELTA,
                BridgeProtocol.EV_ERROR
        ), events.stream().map(BridgeEnvelope::type).toList());
        assertEquals("think-more", events.subList(0, 2).stream()
                .map(e -> e.payload().path(BridgeProtocol.FIELD_DELTA).asText())
                .reduce("", String::concat));
        assertEquals("answer-done", events.subList(2, 4).stream()
                .map(e -> e.payload().path(BridgeProtocol.FIELD_DELTA).asText())
                .reduce("", String::concat));
    }

    private static List<BridgeEnvelope> decodeLines(
            BridgeCodec codec,
            ByteArrayOutputStream bytes
    ) throws Exception {
        List<BridgeEnvelope> result = new ArrayList<>();
        for (String line : bytes.toString(StandardCharsets.UTF_8).lines().toList()) {
            if (!line.isBlank()) {
                result.add(codec.decode(line));
            }
        }
        return result;
    }
}
