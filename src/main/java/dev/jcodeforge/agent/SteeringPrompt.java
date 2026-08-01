package dev.jcodeforge.agent;

import java.util.Objects;

/** A correction offered while an agent turn is already running. */
public record SteeringPrompt(String id, String text) {
    public SteeringPrompt {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(text, "text");
        if (id.isBlank()) {
            throw new IllegalArgumentException("steering prompt id must not be blank");
        }
        if (text.isBlank()) {
            throw new IllegalArgumentException("steering prompt text must not be blank");
        }
    }
}
