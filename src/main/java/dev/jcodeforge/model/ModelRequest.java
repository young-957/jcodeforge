package dev.jcodeforge.model;

import java.util.List;
import java.util.Objects;

public record ModelRequest(
        String model,
        int maxTokens,
        String systemPrompt,
        List<ChatMessage> messages,
        List<ToolSpec> tools,
        ReasoningEffort reasoningEffort
) {
    public ModelRequest {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(systemPrompt, "systemPrompt");
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
        Objects.requireNonNull(reasoningEffort, "reasoningEffort");
        if (model.isBlank()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be positive");
        }
    }

    public ModelRequest(
            String model,
            int maxTokens,
            String systemPrompt,
            List<ChatMessage> messages,
            List<ToolSpec> tools
    ) {
        this(model, maxTokens, systemPrompt, messages, tools, ReasoningEffort.AUTO);
    }
}
