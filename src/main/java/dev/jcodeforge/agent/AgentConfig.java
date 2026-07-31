package dev.jcodeforge.agent;

import java.util.Objects;

public record AgentConfig(
        String model,
        int maxTokens,
        int maxTurns,
        String systemPrompt
) {
    public AgentConfig {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(systemPrompt, "systemPrompt");
        if (model.isBlank()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be positive");
        }
        if (maxTurns <= 0) {
            throw new IllegalArgumentException("maxTurns must be positive");
        }
    }
}

