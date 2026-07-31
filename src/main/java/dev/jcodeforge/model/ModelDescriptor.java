package dev.jcodeforge.model;

import java.util.Objects;

public record ModelDescriptor(
        String id,
        String displayName,
        long contextWindow,
        long createdAt
) {
    public ModelDescriptor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        if (id.isBlank()) {
            throw new IllegalArgumentException("model id must not be blank");
        }
        if (displayName.isBlank()) {
            displayName = id;
        }
        if (contextWindow < 0 || createdAt < 0) {
            throw new IllegalArgumentException("model metadata values must not be negative");
        }
    }
}
