package dev.jcodeforge.session;

import java.time.Instant;
import java.util.Objects;

/**
 * A user prompt waiting for a future agent turn.
 *
 * <p>The identifier is stable across edits and reordering so the desktop can
 * update one row without guessing from its text. Queue entries are persisted
 * separately from chat messages: they become conversation history only when
 * the scheduler dequeues them.</p>
 */
public record QueuedPrompt(
        String id,
        String text,
        Instant createdAt
) {
    public QueuedPrompt {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(createdAt, "createdAt");
        if (id.isBlank()) {
            throw new IllegalArgumentException("queued prompt id must not be blank");
        }
        if (text.isBlank()) {
            throw new IllegalArgumentException("queued prompt text must not be blank");
        }
    }

    public QueuedPrompt withText(String replacement) {
        return new QueuedPrompt(id, replacement, createdAt);
    }
}
