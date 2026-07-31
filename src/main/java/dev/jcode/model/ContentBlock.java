package dev.jcode.model;

public sealed interface ContentBlock permits
        TextBlock,
        ThinkingBlock,
        RedactedThinkingBlock,
        ToolCallBlock,
        ToolResultBlock {
}
