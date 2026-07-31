package dev.jcodeforge.model;

import java.util.List;
import java.util.Objects;

public record ChatMessage(Role role, List<ContentBlock> content) {
    public ChatMessage {
        Objects.requireNonNull(role, "role");
        content = List.copyOf(Objects.requireNonNull(content, "content"));
        if (content.isEmpty()) {
            throw new IllegalArgumentException("A message must contain at least one content block");
        }
    }

    public static ChatMessage userText(String text) {
        return new ChatMessage(Role.USER, List.of(new TextBlock(text)));
    }

    public static ChatMessage assistant(List<ContentBlock> blocks) {
        return new ChatMessage(Role.ASSISTANT, blocks);
    }

    public static ChatMessage toolResults(List<ToolResultBlock> blocks) {
        return new ChatMessage(Role.USER, List.copyOf(blocks));
    }
}

