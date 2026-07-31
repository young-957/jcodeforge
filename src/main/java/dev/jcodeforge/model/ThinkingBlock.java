package dev.jcodeforge.model;

import java.util.Objects;

/**
 * Provider-supplied reasoning content that must be preserved in conversation
 * history. The CLI may optionally render it separately from assistant text.
 */
public record ThinkingBlock(String thinking, String signature) implements ContentBlock {
    public ThinkingBlock {
        Objects.requireNonNull(thinking, "thinking");
        signature = signature == null ? "" : signature;
    }
}
