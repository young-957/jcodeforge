package dev.jcodeforge.provider;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SseEventReaderTest {
    @Test
    void readsMultilineDataCommentsBomAndAnEventAtEof() throws Exception {
        String source = "\uFEFFevent: custom\n"
                + "data: first\n"
                + "data: second\n"
                + "\n"
                + ": keepalive\n"
                + "data: tail";
        List<SseEventReader.Event> events = new ArrayList<>();

        SseEventReader.read(
                new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)),
                events::add
        );

        assertEquals(
                List.of(
                        new SseEventReader.Event("custom", "first\nsecond"),
                        new SseEventReader.Event("message", "tail")
                ),
                events
        );
    }
}
