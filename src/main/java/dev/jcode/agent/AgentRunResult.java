package dev.jcode.agent;

import dev.jcode.model.StopReason;
import dev.jcode.model.TokenUsage;

import java.util.Objects;

public record AgentRunResult(
        String finalText,
        StopReason stopReason,
        int turns,
        TokenUsage usage
) {
    public AgentRunResult {
        Objects.requireNonNull(finalText, "finalText");
        Objects.requireNonNull(stopReason, "stopReason");
        Objects.requireNonNull(usage, "usage");
    }
}

