package dev.jcodeforge.model;

import java.util.Objects;

public record ToolResultBlock(String toolUseId, String content, boolean error) implements ContentBlock {
    public ToolResultBlock {
        Objects.requireNonNull(toolUseId, "toolUseId");
        Objects.requireNonNull(content, "content");
    }
}

