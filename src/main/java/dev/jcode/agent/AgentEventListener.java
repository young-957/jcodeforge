package dev.jcode.agent;

import dev.jcode.model.ModelRetry;
import dev.jcode.model.ToolCallBlock;
import dev.jcode.tools.ToolExecutionResult;

public interface AgentEventListener {
    default void onModelRequest(int turn, int messageCount) {
    }

    default void onAssistantTextDelta(String text) {
    }

    default void onAssistantTextComplete() {
    }

    default void onModelRetry(ModelRetry retry) {
    }

    default void onToolStart(ToolCallBlock call, String description) {
    }

    default void onToolFinish(ToolCallBlock call, ToolExecutionResult result) {
    }

    default void onStatus(String message) {
    }

    static AgentEventListener noop() {
        return new AgentEventListener() {
        };
    }
}
