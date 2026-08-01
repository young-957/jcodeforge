package dev.jcodeforge.session;

import dev.jcodeforge.model.ChatMessage;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record SessionState(
        String id,
        Instant createdAt,
        Instant updatedAt,
        Path transcript,
        String provider,
        String model,
        List<ChatMessage> history,
        List<QueuedPrompt> queuedPrompts
) {
    public SessionState {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(transcript, "transcript");
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(model, "model");
        history = List.copyOf(Objects.requireNonNull(history, "history"));
        queuedPrompts = List.copyOf(Objects.requireNonNull(queuedPrompts, "queuedPrompts"));
    }
}
