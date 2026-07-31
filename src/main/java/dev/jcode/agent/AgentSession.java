package dev.jcode.agent;

import dev.jcode.model.ChatMessage;
import dev.jcode.model.ContentBlock;
import dev.jcode.model.ModelClient;
import dev.jcode.model.ModelException;
import dev.jcode.model.ModelRequest;
import dev.jcode.model.ModelResponse;
import dev.jcode.model.ModelRetry;
import dev.jcode.model.ModelStreamListener;
import dev.jcode.model.Role;
import dev.jcode.model.StopReason;
import dev.jcode.model.TextBlock;
import dev.jcode.model.TokenUsage;
import dev.jcode.model.ToolCallBlock;
import dev.jcode.model.ToolResultBlock;
import dev.jcode.permission.PermissionDecision;
import dev.jcode.permission.PermissionPolicy;
import dev.jcode.permission.PermissionPrompter;
import dev.jcode.session.SessionJournal;
import dev.jcode.tools.Tool;
import dev.jcode.tools.ToolContext;
import dev.jcode.tools.ToolExecutionResult;
import dev.jcode.tools.ToolRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The single agentic loop. It knows how to route structured calls but knows
 * nothing about provider JSON, concrete tools, or terminal input.
 */
public final class AgentSession implements SessionControl {
    private final AgentConfig config;
    private final ModelClient modelClient;
    private final ToolRegistry toolRegistry;
    private final ToolContext toolContext;
    private final PermissionPolicy permissionPolicy;
    private final PermissionPrompter permissionPrompter;
    private final AgentEventListener events;
    private final SessionJournal sessionJournal;
    private final List<ChatMessage> history;
    private String model;

    public AgentSession(
            AgentConfig config,
            ModelClient modelClient,
            ToolRegistry toolRegistry,
            ToolContext toolContext,
            PermissionPolicy permissionPolicy,
            PermissionPrompter permissionPrompter,
            AgentEventListener events
    ) {
        this(
                config,
                modelClient,
                toolRegistry,
                toolContext,
                permissionPolicy,
                permissionPrompter,
                events,
                List.of(),
                SessionJournal.noop()
        );
    }

    public AgentSession(
            AgentConfig config,
            ModelClient modelClient,
            ToolRegistry toolRegistry,
            ToolContext toolContext,
            PermissionPolicy permissionPolicy,
            PermissionPrompter permissionPrompter,
            AgentEventListener events,
            List<ChatMessage> initialHistory,
            SessionJournal sessionJournal
    ) {
        this.config = Objects.requireNonNull(config, "config");
        this.modelClient = Objects.requireNonNull(modelClient, "modelClient");
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.toolContext = Objects.requireNonNull(toolContext, "toolContext");
        this.permissionPolicy = Objects.requireNonNull(permissionPolicy, "permissionPolicy");
        this.permissionPrompter = Objects.requireNonNull(permissionPrompter, "permissionPrompter");
        this.events = Objects.requireNonNull(events, "events");
        this.sessionJournal = Objects.requireNonNull(sessionJournal, "sessionJournal");
        this.history = new ArrayList<>(
                Objects.requireNonNull(initialHistory, "initialHistory")
        );
        this.model = config.model();
    }

    public AgentRunResult submit(String userInput) {
        if (userInput == null || userInput.isBlank()) {
            throw new IllegalArgumentException("userInput must not be blank");
        }
        if (hasPendingTurn()) {
            throw new ModelException(
                    "The previous turn is still pending. Use /retry to continue it "
                            + "or /clear to discard it."
            );
        }
        appendMessage(ChatMessage.userText(userInput));
        return runPendingTurn();
    }

    @Override
    public AgentRunResult retry() {
        if (!hasPendingTurn()) {
            throw new IllegalStateException("There is no failed or interrupted turn to retry");
        }
        return runPendingTurn();
    }

    private AgentRunResult runPendingTurn() {
        long totalInputTokens = 0;
        long totalOutputTokens = 0;
        String lastText = "";

        for (int turn = 1; turn <= config.maxTurns(); turn++) {
            events.onModelRequest(turn, history.size());
            ModelResponse response;
            try {
                response = modelClient.stream(
                        new ModelRequest(
                                model,
                                config.maxTokens(),
                                config.systemPrompt(),
                                history,
                                toolRegistry.specs()
                        ),
                        streamListener()
                );
            } finally {
                events.onAssistantTextComplete();
            }
            totalInputTokens += response.usage().inputTokens();
            totalOutputTokens += response.usage().outputTokens();
            appendMessage(ChatMessage.assistant(response.content()));

            for (ContentBlock block : response.content()) {
                if (block instanceof TextBlock text && !text.text().isEmpty()) {
                    lastText = lastText + text.text();
                }
            }

            List<ToolCallBlock> toolCalls = response.toolCalls();
            if (toolCalls.isEmpty()) {
                return new AgentRunResult(
                        lastText,
                        response.stopReason(),
                        turn,
                        new TokenUsage(totalInputTokens, totalOutputTokens)
                );
            }

            List<ToolResultBlock> results = new ArrayList<>(toolCalls.size());
            for (ToolCallBlock call : toolCalls) {
                results.add(executeTool(call));
            }
            appendMessage(ChatMessage.toolResults(results));
            lastText = "";
        }

        events.onStatus("Stopped after reaching the configured maximum number of turns.");
        return new AgentRunResult(
                lastText,
                StopReason.MAX_TURNS,
                config.maxTurns(),
                new TokenUsage(totalInputTokens, totalOutputTokens)
        );
    }

    private ModelStreamListener streamListener() {
        return new ModelStreamListener() {
            @Override
            public void onTextDelta(String text) {
                events.onAssistantTextDelta(text);
            }

            @Override
            public void onRetry(ModelRetry retry) {
                events.onModelRetry(retry);
            }
        };
    }

    @Override
    public void clear() {
        sessionJournal.cleared();
        history.clear();
        toolContext.readLedger().forgetAll();
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public void switchModel(String model) {
        Objects.requireNonNull(model, "model");
        String normalized = model.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (normalized.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("model ID must not contain whitespace");
        }
        if (!this.model.equals(normalized)) {
            sessionJournal.modelChanged(normalized);
            this.model = normalized;
        }
    }

    @Override
    public int messageCount() {
        return history.size();
    }

    @Override
    public boolean hasPendingTurn() {
        return !history.isEmpty() && history.get(history.size() - 1).role() == Role.USER;
    }

    public List<ChatMessage> history() {
        return List.copyOf(history);
    }

    private void appendMessage(ChatMessage message) {
        sessionJournal.appendMessage(message);
        history.add(message);
    }

    private ToolResultBlock executeTool(ToolCallBlock call) {
        Tool tool = toolRegistry.find(call.name()).orElse(null);
        if (tool == null) {
            ToolExecutionResult result = ToolExecutionResult.error("Unknown tool: " + call.name());
            events.onToolFinish(call, result);
            return new ToolResultBlock(call.id(), result.output(), true);
        }

        PermissionDecision decision = permissionPolicy.decide(tool, call.input());
        if (decision == PermissionDecision.DENY) {
            ToolExecutionResult result = ToolExecutionResult.error(
                    "Permission denied for " + tool.spec().name() + " in the current mode"
            );
            events.onToolFinish(call, result);
            return new ToolResultBlock(call.id(), result.output(), true);
        }
        if (decision == PermissionDecision.ASK && !permissionPrompter.approve(tool, call.input())) {
            ToolExecutionResult result = ToolExecutionResult.error(
                    "User declined permission for " + tool.spec().name()
            );
            events.onToolFinish(call, result);
            return new ToolResultBlock(call.id(), result.output(), true);
        }

        events.onToolStart(call, tool.describeAction(call.input()));
        ToolExecutionResult result;
        try {
            result = tool.execute(call.input(), toolContext);
        } catch (RuntimeException e) {
            result = ToolExecutionResult.error(
                    "Tool failed: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())
            );
        }
        events.onToolFinish(call, result);
        return new ToolResultBlock(call.id(), result.output(), !result.success());
    }
}
