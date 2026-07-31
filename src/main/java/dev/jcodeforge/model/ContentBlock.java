package dev.jcodeforge.model;

public sealed interface ContentBlock permits
        TextBlock,
        ThinkingBlock,
        RedactedThinkingBlock,
        ToolCallBlock,
        ToolResultBlock {
}
