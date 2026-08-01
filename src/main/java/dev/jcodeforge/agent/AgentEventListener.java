package dev.jcodeforge.agent;

import dev.jcodeforge.model.ModelRetry;
import dev.jcodeforge.model.ToolCallBlock;
import dev.jcodeforge.tools.ToolExecutionResult;

public interface AgentEventListener {
    default void onModelRequest(int turn, int messageCount) {
    }

    default void onAssistantThinkingDelta(String thinking) {
    }

    default void onAssistantTextDelta(String text) {
    }

    default void onAssistantTextComplete() {
    }

    default void onModelRetry(ModelRetry retry) {
    }

    /** Called after a mid-turn correction has entered model-visible history. */
    default void onSteerApplied(SteeringPrompt prompt) {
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
