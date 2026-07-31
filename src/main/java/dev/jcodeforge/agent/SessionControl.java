package dev.jcodeforge.agent;

import dev.jcodeforge.model.ReasoningEffort;

/**
 * Narrow runtime-control surface used by interactive commands.
 */
public interface SessionControl {
    String model();

    void switchModel(String model);

    default ReasoningEffort reasoningEffort() {
        return ReasoningEffort.AUTO;
    }

    default void switchReasoningEffort(ReasoningEffort effort) {
        throw new UnsupportedOperationException("Reasoning effort cannot be changed");
    }

    void clear();

    int messageCount();

    default boolean hasPendingTurn() {
        return false;
    }

    default AgentRunResult retry() {
        throw new IllegalStateException("There is no pending turn to retry");
    }
}
