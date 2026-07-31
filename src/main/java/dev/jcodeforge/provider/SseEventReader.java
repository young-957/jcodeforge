package dev.jcodeforge.provider;

import dev.jcodeforge.model.ModelException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Minimal UTF-8 Server-Sent Events reader shared by provider adapters.
 */
public final class SseEventReader {
    private static final int MAXIMUM_EVENT_CHARS = 16 * 1024 * 1024;

    private SseEventReader() {
    }

    public static void read(InputStream input, EventConsumer consumer) throws IOException {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(consumer, "consumer");
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(input, StandardCharsets.UTF_8)
        );
        String eventName = "";
        StringBuilder data = new StringBuilder();
        boolean firstLine = true;
        String line;
        while ((line = reader.readLine()) != null) {
            if (firstLine) {
                firstLine = false;
                if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
                    line = line.substring(1);
                }
            }
            if (line.isEmpty()) {
                if (!dispatch(consumer, eventName, data)) {
                    return;
                }
                eventName = "";
                data.setLength(0);
                continue;
            }
            if (line.startsWith(":")) {
                continue;
            }

            int separator = line.indexOf(':');
            String field = separator < 0 ? line : line.substring(0, separator);
            String value = separator < 0 ? "" : line.substring(separator + 1);
            if (value.startsWith(" ")) {
                value = value.substring(1);
            }
            if (field.equals("event")) {
                eventName = value;
            } else if (field.equals("data")) {
                if (!data.isEmpty()) {
                    data.append('\n');
                }
                data.append(value);
                if (data.length() > MAXIMUM_EVENT_CHARS) {
                    throw new ModelException("SSE event exceeded the 16 MiB safety limit");
                }
            }
        }
        dispatch(consumer, eventName, data);
    }

    private static boolean dispatch(
            EventConsumer consumer,
            String eventName,
            StringBuilder data
    ) throws IOException {
        if (data.isEmpty()) {
            return true;
        }
        return consumer.accept(
                new Event(eventName.isBlank() ? "message" : eventName, data.toString())
        );
    }

    public record Event(String name, String data) {
        public Event {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(data, "data");
        }
    }

    @FunctionalInterface
    public interface EventConsumer {
        boolean accept(Event event) throws IOException;
    }
}
