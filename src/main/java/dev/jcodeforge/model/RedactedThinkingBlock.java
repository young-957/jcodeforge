package dev.jcodeforge.model;

import java.util.Objects;

/**
 * Opaque reasoning payload returned by an Anthropic-compatible provider.
 */
public record RedactedThinkingBlock(String data) implements ContentBlock {
    public RedactedThinkingBlock {
        Objects.requireNonNull(data, "data");
    }
}
