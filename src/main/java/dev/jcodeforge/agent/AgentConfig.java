package dev.jcodeforge.agent;

import dev.jcodeforge.model.ReasoningEffort;

import java.util.Objects;

public record AgentConfig(
        String model,
        int maxTokens,
        int maxTurns,
        String systemPrompt,
        ReasoningEffort reasoningEffort
) {
    public AgentConfig {
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(systemPrompt, "systemPrompt");
        Objects.requireNonNull(reasoningEffort, "reasoningEffort");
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

    public AgentConfig(String model, int maxTokens, int maxTurns, String systemPrompt) {
        this(model, maxTokens, maxTurns, systemPrompt, ReasoningEffort.AUTO);
    }
}
