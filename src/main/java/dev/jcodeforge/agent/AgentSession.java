package dev.jcodeforge.agent;

import dev.jcodeforge.model.ChatMessage;
import dev.jcodeforge.model.ContentBlock;
import dev.jcodeforge.model.ModelClient;
import dev.jcodeforge.model.ModelException;
import dev.jcodeforge.model.ModelRequest;
import dev.jcodeforge.model.ModelResponse;
import dev.jcodeforge.model.ModelRetry;
import dev.jcodeforge.model.ModelStreamListener;
import dev.jcodeforge.model.ReasoningEffort;
import dev.jcodeforge.model.Role;
import dev.jcodeforge.model.StopReason;
import dev.jcodeforge.model.TextBlock;
import dev.jcodeforge.model.TokenUsage;
import dev.jcodeforge.model.ToolCallBlock;
import dev.jcodeforge.model.ToolResultBlock;
import dev.jcodeforge.permission.PermissionDecision;
import dev.jcodeforge.permission.PermissionPolicy;
import dev.jcodeforge.permission.PermissionPrompter;
import dev.jcodeforge.permission.PermissionResponse;
import dev.jcodeforge.session.SessionJournal;
import dev.jcodeforge.session.QueuedPrompt;
import dev.jcodeforge.tools.Tool;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolExecutionResult;
import dev.jcodeforge.tools.ToolRegistry;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The single agentic loop. It knows how to route structured calls but knows
 * nothing about provider JSON, concrete tools, or terminal input.
 */
public final class AgentSession implements SessionControl {
    private final AgentConfig config;
    private final ModelClient modelClient;
    private final ToolRegistry toolRegistry;
    private final ToolContext toolContext;
    private volatile PermissionPolicy permissionPolicy;
    private final PermissionPrompter permissionPrompter;
    private final AgentEventListener events;
    private final SessionJournal sessionJournal;
    private final List<ChatMessage> history;
    private final Set<String> sessionAllowedTools = new HashSet<>();
    private final Object steeringLock = new Object();
    private final Deque<SteeringPrompt> steeringInbox = new ArrayDeque<>();
    private String model;
    private ReasoningEffort reasoningEffort;
    private volatile Thread runningThread;
    private volatile boolean cancelRequested;
    private boolean acceptingSteers;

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
        this.reasoningEffort = config.reasoningEffort();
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

    /**
     * Append a user message and run a turn even when a previous turn is still
     * pending (e.g. after an interrupt). The new message acts as a correction:
     * the model sees the original request plus the correction and decides
     * whether to continue. The CLI keeps the blocking {@link #submit(String)};
     * the desktop Bridge uses this so interrupt-then-redirect works like a
     * chat UI instead of forcing a clear.
     */
    public AgentRunResult submitCorrection(String userInput) {
        if (userInput == null || userInput.isBlank()) {
            throw new IllegalArgumentException("userInput must not be blank");
        }
        appendMessage(ChatMessage.userText(userInput));
        return runPendingTurn();
    }

    /**
     * Starts a queued turn with one atomic journal event that both removes the
     * queue entry and appends its user message. This closes the crash window
     * between dequeue and conversation persistence.
     */
    public AgentRunResult submitQueuedPrompt(QueuedPrompt prompt) {
        Objects.requireNonNull(prompt, "prompt");
        sessionJournal.queuedPromptStarted(prompt);
        history.add(ChatMessage.userText(prompt.text()));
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
        cancelRequested = false;
        runningThread = Thread.currentThread();
        synchronized (steeringLock) {
            acceptingSteers = true;
        }
        try {
            return runPendingTurnLoop();
        } finally {
            persistUnappliedSteers();
            runningThread = null;
        }
    }

    private AgentRunResult runPendingTurnLoop() {
        long totalInputTokens = 0;
        long totalOutputTokens = 0;
        StringBuilder lastText = new StringBuilder();

        for (int turn = 1; turn <= config.maxTurns(); turn++) {
            if (cancelRequested) {
                throw new CancelledException();
            }
            appendSteers(drainSteers());
            events.onModelRequest(turn, history.size());
            ModelResponse response;
            try {
                response = modelClient.stream(
                        new ModelRequest(
                                model,
                                config.maxTokens(),
                                config.systemPrompt(),
                                history,
                                toolRegistry.specs(),
                                reasoningEffort
                        ),
                        streamListener()
                );
            } catch (RuntimeException failure) {
                if (cancelRequested) {
                    throw new CancelledException();
                }
                throw failure;
            } finally {
                events.onAssistantTextComplete();
            }
            totalInputTokens += response.usage().inputTokens();
            totalOutputTokens += response.usage().outputTokens();
            appendMessage(ChatMessage.assistant(response.content()));

            for (ContentBlock block : response.content()) {
                if (block instanceof TextBlock text && !text.text().isEmpty()) {
                    lastText.append(text.text());
                }
            }

            List<ToolCallBlock> toolCalls = response.toolCalls();
            if (toolCalls.isEmpty()) {
                List<SteeringPrompt> steers = drainSteersOrCloseIntake();
                if (!steers.isEmpty()) {
                    appendSteers(steers);
                    lastText.setLength(0);
                    continue;
                }
                return new AgentRunResult(
                        lastText.toString(),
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
            appendSteers(drainSteers());
            lastText.setLength(0);
        }

        closeSteeringIntake();
        events.onStatus("Stopped after reaching the configured maximum number of turns.");
        return new AgentRunResult(
                lastText.toString(),
                StopReason.MAX_TURNS,
                config.maxTurns(),
                new TokenUsage(totalInputTokens, totalOutputTokens)
        );
    }

    private ModelStreamListener streamListener() {
        return new ModelStreamListener() {
            @Override
            public void onThinkingDelta(String thinking) {
                events.onAssistantThinkingDelta(thinking);
            }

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
    public ReasoningEffort reasoningEffort() {
        return reasoningEffort;
    }

    @Override
    public void switchReasoningEffort(ReasoningEffort effort) {
        reasoningEffort = Objects.requireNonNull(effort, "effort");
    }

    public void switchPermissionPolicy(PermissionPolicy policy) {
        permissionPolicy = Objects.requireNonNull(policy, "policy");
    }

    @Override
    public int messageCount() {
        return history.size();
    }

    @Override
    public boolean hasPendingTurn() {
        return !history.isEmpty() && history.get(history.size() - 1).role() == Role.USER;
    }

    /**
     * Cooperatively request cancellation of the currently running turn. The
     * agent loop checks the flag between turns and interrupts the in-flight
     * model request; a {@link CancelledException} is thrown from
     * {@link #submit(String)} or {@link #retry()} once observed.
     */
    public void cancel() {
        cancelRequested = true;
        Thread thread = runningThread;
        if (thread != null) {
            thread.interrupt();
        }
    }

    /**
     * Offers a correction to the currently running turn.
     *
     * <p>The text is not appended from the caller thread. The agent's single
     * run loop drains the inbox after a complete assistant/tool boundary, which
     * keeps provider message ordering valid. Returning {@code false} means the
     * terminal boundary has already closed; callers should enqueue a future
     * turn instead.</p>
     */
    public boolean offerSteer(SteeringPrompt prompt) {
        Objects.requireNonNull(prompt, "prompt");
        synchronized (steeringLock) {
            if (!acceptingSteers || cancelRequested) {
                return false;
            }
            steeringInbox.addLast(prompt);
            return true;
        }
    }

    public boolean isCancelled() {
        return cancelRequested;
    }

    public List<ChatMessage> history() {
        return List.copyOf(history);
    }

    private void appendMessage(ChatMessage message) {
        sessionJournal.appendMessage(message);
        history.add(message);
    }

    private List<SteeringPrompt> drainSteers() {
        synchronized (steeringLock) {
            return drainSteersLocked();
        }
    }

    /** Atomically drains corrections or closes the race window before return. */
    private List<SteeringPrompt> drainSteersOrCloseIntake() {
        synchronized (steeringLock) {
            if (steeringInbox.isEmpty()) {
                acceptingSteers = false;
                return List.of();
            }
            return drainSteersLocked();
        }
    }

    private List<SteeringPrompt> drainSteersLocked() {
        if (steeringInbox.isEmpty()) {
            return List.of();
        }
        List<SteeringPrompt> drained = new ArrayList<>(steeringInbox);
        steeringInbox.clear();
        return drained;
    }

    private void appendSteers(List<SteeringPrompt> prompts) {
        for (SteeringPrompt prompt : prompts) {
            appendMessage(ChatMessage.userText(prompt.text()));
            events.onSteerApplied(prompt);
        }
    }

    private void closeSteeringIntake() {
        synchronized (steeringLock) {
            acceptingSteers = false;
        }
    }

    /**
     * A failure or cancellation must not silently lose an already acknowledged
     * steer. Persist it as pending user context so Retry can continue safely.
     */
    private void persistUnappliedSteers() {
        List<SteeringPrompt> pending;
        synchronized (steeringLock) {
            acceptingSteers = false;
            pending = drainSteersLocked();
        }
        appendSteers(pending);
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
        if (decision == PermissionDecision.ASK && !sessionAllowedTools.contains(tool.spec().name())) {
            PermissionResponse response = Objects.requireNonNull(
                    permissionPrompter.request(tool, call.input()),
                    "permission response"
            );
            if (response == PermissionResponse.ALLOW_FOR_SESSION) {
                sessionAllowedTools.add(tool.spec().name());
            } else if (response == PermissionResponse.DENY_ONCE) {
                ToolExecutionResult result = ToolExecutionResult.error(
                        "User declined permission for " + tool.spec().name()
                                + ". This denial applies to this tool call only; "
                                + "do not retry the same restricted action."
                );
                events.onToolFinish(call, result);
                return new ToolResultBlock(call.id(), result.output(), true);
            }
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
