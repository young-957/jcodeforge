package dev.jcodeforge.model;

import java.util.Objects;

/**
 * Provider-supplied reasoning content that must be preserved in conversation
 * history but is not shown as assistant text.
 */
public record ThinkingBlock(String thinking, String signature) implements ContentBlock {
    public ThinkingBlock {
        Objects.requireNonNull(thinking, "thinking");
        signature = signature == null ? "" : signature;
    }
}
