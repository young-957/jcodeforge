package dev.jcodeforge.agent;

/**
 * Narrow runtime-control surface used by interactive commands.
 */
public interface SessionControl {
    String model();

    void switchModel(String model);

    void clear();

    int messageCount();

    default boolean hasPendingTurn() {
        return false;
    }

    default AgentRunResult retry() {
        throw new IllegalStateException("There is no pending turn to retry");
    }
}
