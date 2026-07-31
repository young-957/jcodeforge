package dev.jcodeforge.model;

import java.util.List;
import java.util.Objects;

public record ModelResponse(
        List<ContentBlock> content,
        StopReason stopReason,
        TokenUsage usage
) {
    public ModelResponse {
        content = List.copyOf(Objects.requireNonNull(content, "content"));
        Objects.requireNonNull(stopReason, "stopReason");
        Objects.requireNonNull(usage, "usage");
    }

    public List<ToolCallBlock> toolCalls() {
        return content.stream()
                .filter(ToolCallBlock.class::isInstance)
                .map(ToolCallBlock.class::cast)
                .toList();
    }

    public String text() {
        return content.stream()
                .filter(TextBlock.class::isInstance)
                .map(TextBlock.class::cast)
                .map(TextBlock::text)
                .reduce("", (left, right) -> left + right);
    }
}

