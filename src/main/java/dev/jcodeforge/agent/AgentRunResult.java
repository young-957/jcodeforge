package dev.jcodeforge.agent;

import dev.jcodeforge.model.StopReason;
import dev.jcodeforge.model.TokenUsage;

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

