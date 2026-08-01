package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.agent.AgentConfig;
import dev.jcodeforge.agent.AgentRunResult;
import dev.jcodeforge.agent.AgentSession;
import dev.jcodeforge.agent.CancelledException;
import dev.jcodeforge.agent.SteeringPrompt;
import dev.jcodeforge.model.ModelClient;
import dev.jcodeforge.model.ReasoningEffort;
import dev.jcodeforge.model.StopReason;
import dev.jcodeforge.permission.ModePermissionPolicy;
import dev.jcodeforge.permission.PermissionMode;
import dev.jcodeforge.permission.PermissionPolicy;
import dev.jcodeforge.permission.PermissionResponse;
import dev.jcodeforge.session.QueuedPrompt;
import dev.jcodeforge.session.StoredSession;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolRegistry;
import dev.jcodeforge.workspace.Workspace;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/**
 * One agent session hosted on a dedicated single-thread virtual-thread executor
 * so turns run strictly in order. The blocking permission prompter and the
 * event listener are wired here; state transitions are emitted to the UI.
 */
public final class BridgeSession {
    private static final int MAX_QUEUED_PROMPTS = 100;

    private final String sessionId;
    private final String projectId;
    private final AgentSession agent;
    private final BridgeEventListener listener;
    private final BridgePermissionPrompter prompter;
    private final BridgeEventWriter writer;
    private final StoredSession storedSession;
    private final ExecutorService executor;
    private final Deque<QueuedPrompt> promptQueue;
    private final AtomicLong sequence = new AtomicLong(0);
    private final Object stateLock = new Object();
    private final Object lifecycleLock = new Object();
    private volatile BridgeSessionState state = BridgeSessionState.IDLE;
    private volatile Future<?> currentTask;
    private boolean turnActive;
    private boolean queuePaused;

    public BridgeSession(
            String sessionId,
            String projectId,
            BridgeEventWriter writer,
            Workspace workspace,
            StoredSession storedSession,
            AgentConfig agentConfig,
            ModelClient modelClient,
            ToolRegistry tools,
            ToolContext toolContext,
            PermissionPolicy policy,
            boolean thinkingVisible
    ) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.projectId = projectId;
        this.writer = Objects.requireNonNull(writer, "writer");
        this.storedSession = storedSession;
        this.listener = new BridgeEventListener(
                sessionId,
                projectId,
                writer,
                sequence::incrementAndGet,
                workspace,
                thinkingVisible
        );
        this.prompter = new BridgePermissionPrompter(
                sessionId,
                projectId,
                writer,
                sequence::incrementAndGet,
                workspace,
                () -> setState(BridgeSessionState.WAITING_APPROVAL),
                () -> setState(BridgeSessionState.RUNNING)
        );
        this.agent = new AgentSession(
                Objects.requireNonNull(agentConfig, "agentConfig"),
                Objects.requireNonNull(modelClient, "modelClient"),
                Objects.requireNonNull(tools, "tools"),
                Objects.requireNonNull(toolContext, "toolContext"),
                Objects.requireNonNull(policy, "policy"),
                prompter,
                listener,
                storedSession.state().history(),
                storedSession.journal()
        );
        this.promptQueue = new ArrayDeque<>(storedSession.state().queuedPrompts());
        // Queued work survives a crash, but resuming a session never replays it
        // automatically. The user explicitly resumes the queue in the desktop.
        this.queuePaused = storedSession.resumed() && !promptQueue.isEmpty();
        this.executor = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>(1024),
                runnable -> Thread.ofVirtual().name("jforge-bridge-" + sessionId).unstarted(runnable)
        );
    }

    public String sessionId() {
        return sessionId;
    }

    public String projectId() {
        return projectId;
    }

    public BridgeSessionState state() {
        return state;
    }

    public boolean hasPendingTurn() {
        return agent.hasPendingTurn();
    }

    public void emitInitialState() {
        emitQueueChanged();
        if (agent.hasPendingTurn()) {
            emitNotice("interrupted_turn",
                    "A previous turn is pending. Retry or clear to continue.");
            setState(BridgeSessionState.NEEDS_ATTENTION);
        } else {
            setState(BridgeSessionState.IDLE);
        }
    }

    public void submitPrompt(String text) {
        requireText(text);
        synchronized (lifecycleLock) {
            if (turnActive) {
                throw new IllegalStateException(
                        "A turn is already running. Use prompt.steer or prompt.enqueue."
                );
            }
            turnActive = true;
            currentTask = executor.submit(() -> runTurn(text));
        }
    }

    /** Offer a correction to this run, falling back to a queued turn at a terminal race. */
    public PromptDelivery steerPrompt(String text) {
        requireText(text);
        String id = UUID.randomUUID().toString();
        synchronized (lifecycleLock) {
            if (turnActive && agent.offerSteer(new SteeringPrompt(id, text))) {
                return new PromptDelivery(id, "steer", -1);
            }
            return enqueuePromptLocked(new QueuedPrompt(id, text, Instant.now()));
        }
    }

    public PromptDelivery enqueuePrompt(String text) {
        requireText(text);
        synchronized (lifecycleLock) {
            return enqueuePromptLocked(new QueuedPrompt(
                    UUID.randomUUID().toString(),
                    text,
                    Instant.now()
            ));
        }
    }

    public boolean updateQueuedPrompt(String promptId, String text) {
        requireText(text);
        synchronized (lifecycleLock) {
            List<QueuedPrompt> prompts = new ArrayList<>(promptQueue);
            for (int index = 0; index < prompts.size(); index++) {
                QueuedPrompt existing = prompts.get(index);
                if (existing.id().equals(promptId)) {
                    QueuedPrompt replacement = existing.withText(text);
                    prompts.set(index, replacement);
                    storedSession.journal().queuedPromptUpdated(replacement);
                    replaceQueueLocked(prompts);
                    emitQueueChangedLocked();
                    return true;
                }
            }
            return false;
        }
    }

    public boolean removeQueuedPrompt(String promptId) {
        synchronized (lifecycleLock) {
            List<QueuedPrompt> prompts = new ArrayList<>(promptQueue);
            boolean removed = prompts.removeIf(prompt -> prompt.id().equals(promptId));
            if (!removed) {
                return false;
            }
            storedSession.journal().queuedPromptRemoved(promptId);
            replaceQueueLocked(prompts);
            emitQueueChangedLocked();
            return true;
        }
    }

    public boolean moveQueuedPrompt(String promptId, int targetIndex) {
        synchronized (lifecycleLock) {
            List<QueuedPrompt> prompts = new ArrayList<>(promptQueue);
            int sourceIndex = -1;
            for (int index = 0; index < prompts.size(); index++) {
                if (prompts.get(index).id().equals(promptId)) {
                    sourceIndex = index;
                    break;
                }
            }
            if (sourceIndex < 0) {
                return false;
            }
            QueuedPrompt prompt = prompts.remove(sourceIndex);
            int boundedIndex = Math.max(0, Math.min(targetIndex, prompts.size()));
            prompts.add(boundedIndex, prompt);
            storedSession.journal().queuedPromptsReordered(
                    prompts.stream().map(QueuedPrompt::id).toList()
            );
            replaceQueueLocked(prompts);
            emitQueueChangedLocked();
            return true;
        }
    }

    public void resumeQueue() {
        synchronized (lifecycleLock) {
            queuePaused = false;
            if (!turnActive && !promptQueue.isEmpty()) {
                turnActive = true;
                scheduleNextQueuedLocked();
            } else {
                emitQueueChangedLocked();
            }
        }
    }

    public List<QueuedPrompt> queuedPrompts() {
        synchronized (lifecycleLock) {
            return List.copyOf(promptQueue);
        }
    }

    public boolean queuePaused() {
        synchronized (lifecycleLock) {
            return queuePaused;
        }
    }

    /**
     * Re-runs a failed or interrupted turn without re-appending the user input.
     */
    public void retryPrompt() {
        synchronized (lifecycleLock) {
            if (turnActive) {
                throw new IllegalStateException("A turn is already running");
            }
            if (!agent.hasPendingTurn()) {
                emitNotice("nothing_to_retry", "There is no pending turn to retry.");
                return;
            }
            turnActive = true;
            currentTask = executor.submit(this::runRetry);
        }
    }

    /**
     * Discards the conversation history (agent + journal + read ledger).
     */
    public void clearHistory() {
        synchronized (lifecycleLock) {
            if (turnActive) {
                throw new IllegalStateException("Stop the running turn before clearing the session");
            }
            agent.clear();
            promptQueue.clear();
            queuePaused = false;
            emitQueueChangedLocked();
            emitNotice("cleared", "Conversation and queued prompts cleared.");
            setState(BridgeSessionState.IDLE);
        }
    }

    private void runRetry() {
        boolean continueQueue = false;
        setState(BridgeSessionState.RUNNING);
        try {
            AgentRunResult result = agent.retry();
            emitCompleted(result);
            continueQueue = finishSuccessfulRun();
        } catch (CancelledException e) {
            listener.emitCancelled();
            setState(BridgeSessionState.CANCELLED);
        } catch (RuntimeException e) {
            listener.emitFailure("agent_error", messageOf(e));
            setState(BridgeSessionState.NEEDS_ATTENTION);
        } finally {
            Thread.interrupted();
            finishTurn(continueQueue);
        }
    }

    private void runTurn(String text) {
        runAgentTurn(() -> agent.submitCorrection(text));
    }

    private void runQueuedTurn(QueuedPrompt prompt) {
        runAgentTurn(() -> agent.submitQueuedPrompt(prompt));
    }

    private void runAgentTurn(Supplier<AgentRunResult> action) {
        boolean continueQueue = false;
        setState(BridgeSessionState.RUNNING);
        try {
            AgentRunResult result = action.get();
            emitCompleted(result);
            continueQueue = finishSuccessfulRun();
        } catch (CancelledException e) {
            listener.emitCancelled();
            // A mid-stream cancel leaves a pending user turn, but the desktop UX
            // is to let the user type a correction next - so return to CANCELLED
            // (Send stays enabled) rather than blocking with needs_attention.
            setState(BridgeSessionState.CANCELLED);
        } catch (RuntimeException e) {
            listener.emitFailure("agent_error", messageOf(e));
            setState(BridgeSessionState.NEEDS_ATTENTION);
        } finally {
            Thread.interrupted(); // clear any leftover interrupt from cancel
            finishTurn(continueQueue);
        }
    }

    public void cancel() {
        synchronized (lifecycleLock) {
            queuePaused = !promptQueue.isEmpty();
            emitQueueChangedLocked();
        }
        prompter.denyAllPending();
        agent.cancel();
        Future<?> task = currentTask;
        if (task != null) {
            task.cancel(false);
        }
    }

    private PromptDelivery enqueuePromptLocked(QueuedPrompt prompt) {
        if (promptQueue.size() >= MAX_QUEUED_PROMPTS) {
            throw new IllegalStateException(
                    "Prompt queue is full (maximum " + MAX_QUEUED_PROMPTS + ")"
            );
        }
        storedSession.journal().queuedPromptAdded(prompt);
        promptQueue.addLast(prompt);
        int position = promptQueue.size() - 1;
        if (!turnActive) {
            // An explicit enqueue while idle is also an explicit request to run.
            queuePaused = false;
            turnActive = true;
            scheduleNextQueuedLocked();
        } else {
            emitQueueChangedLocked();
        }
        return new PromptDelivery(prompt.id(), "queue", position);
    }

    private boolean finishSuccessfulRun() {
        if (agent.hasPendingTurn()) {
            setState(BridgeSessionState.NEEDS_ATTENTION);
            return false;
        }
        setState(BridgeSessionState.COMPLETED);
        return true;
    }

    private void finishTurn(boolean canContinueQueue) {
        synchronized (lifecycleLock) {
            currentTask = null;
            if (canContinueQueue && !queuePaused && !promptQueue.isEmpty()) {
                scheduleNextQueuedLocked();
                return;
            }
            if (!canContinueQueue && !promptQueue.isEmpty() && !queuePaused) {
                queuePaused = true;
                emitQueueChangedLocked();
            }
            turnActive = false;
        }
    }

    /** lifecycleLock must be held. */
    private void scheduleNextQueuedLocked() {
        QueuedPrompt next = promptQueue.getFirst();
        promptQueue.removeFirst();
        emitQueueChangedLocked();
        currentTask = executor.submit(() -> {
            emitDequeued(next);
            runQueuedTurn(next);
        });
    }

    private void replaceQueueLocked(List<QueuedPrompt> prompts) {
        promptQueue.clear();
        promptQueue.addAll(prompts);
    }

    private void emitQueueChanged() {
        synchronized (lifecycleLock) {
            emitQueueChangedLocked();
        }
    }

    /** lifecycleLock must be held. */
    private void emitQueueChangedLocked() {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put("paused", queuePaused);
        var prompts = payload.putArray("prompts");
        for (QueuedPrompt prompt : promptQueue) {
            ObjectNode item = prompts.addObject();
            item.put(BridgeProtocol.FIELD_PROMPT_ID, prompt.id());
            item.put(BridgeProtocol.FIELD_TEXT, prompt.text());
            item.put("createdAt", prompt.createdAt().toString());
        }
        writer.sessionEvent(
                BridgeProtocol.EV_PROMPT_QUEUE_CHANGED,
                projectId,
                sessionId,
                sequence.incrementAndGet(),
                payload
        );
    }

    private void emitDequeued(QueuedPrompt prompt) {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put(BridgeProtocol.FIELD_PROMPT_ID, prompt.id());
        payload.put(BridgeProtocol.FIELD_TEXT, prompt.text());
        writer.sessionEvent(
                BridgeProtocol.EV_PROMPT_DEQUEUED,
                projectId,
                sessionId,
                sequence.incrementAndGet(),
                payload
        );
    }

    private static void requireText(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("prompt text must not be blank");
        }
    }

    public boolean respondPermission(String permissionId, PermissionResponse response) {
        return prompter.respond(permissionId, response);
    }

    public void switchModel(String model) {
        agent.switchModel(model);
        emitNotice("model_changed", "Model switched to " + model);
    }

    public void switchReasoning(ReasoningEffort effort) {
        agent.switchReasoningEffort(effort);
        emitNotice("reasoning_changed", "Reasoning effort set to " + effort.apiValue());
    }

    public void setThinkingVisible(boolean visible) {
        listener.setThinkingVisible(visible);
        emitNotice("thinking_changed", "Thinking display " + (visible ? "enabled" : "disabled"));
    }

    public void switchPermissionMode(PermissionMode mode) {
        agent.switchPermissionPolicy(new ModePermissionPolicy(mode));
        emitNotice("permission_mode_changed", "Permission mode set to " + mode.cliValue());
    }

    public void close() {
        // Closing is a lifecycle boundary, not merely an executor shutdown.
        // Interrupt the active model/tool request and resolve permission waits
        // before waiting for the single session worker to terminate, so the
        // journal lock can be released promptly and safely.
        prompter.denyAllPending();
        agent.cancel();
        Future<?> task = currentTask;
        if (task != null) {
            task.cancel(true);
        }
        executor.shutdownNow();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException(
                        "Session worker did not stop before its transcript lock deadline: "
                                + sessionId
                );
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                    "Interrupted while closing session: " + sessionId,
                    e
            );
        }
        if (storedSession != null) {
            storedSession.close();
        }
    }

    private void emitCompleted(AgentRunResult result) {
        ObjectNode completed = writer.mapper().createObjectNode();
        completed.put("stopReason", stopReasonWire(result.stopReason()));
        completed.put("turns", result.turns());
        ObjectNode usage = completed.putObject("usage");
        usage.put("inputTokens", result.usage().inputTokens());
        usage.put("outputTokens", result.usage().outputTokens());
        writer.sessionEvent(
                BridgeProtocol.EV_ASSISTANT_MESSAGE_COMPLETED,
                projectId,
                sessionId,
                sequence.incrementAndGet(),
                completed
        );
        ObjectNode usageEvent = writer.mapper().createObjectNode();
        usageEvent.put("inputTokens", result.usage().inputTokens());
        usageEvent.put("outputTokens", result.usage().outputTokens());
        writer.sessionEvent(
                BridgeProtocol.EV_USAGE_UPDATED,
                projectId,
                sessionId,
                sequence.incrementAndGet(),
                usageEvent
        );
    }

    private void emitNotice(String code, String message) {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put("severity", "info");
        payload.put("code", code);
        payload.put("message", message);
        writer.sessionEvent(
                BridgeProtocol.EV_ERROR,
                projectId,
                sessionId,
                sequence.incrementAndGet(),
                payload
        );
    }

    private void setState(BridgeSessionState next) {
        synchronized (stateLock) {
            if (state == next) {
                return;
            }
            state = next;
        }
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put(BridgeProtocol.FIELD_STATE, next.wireValue());
        writer.sessionEvent(
                BridgeProtocol.EV_SESSION_STATE_CHANGED,
                projectId,
                sessionId,
                sequence.incrementAndGet(),
                payload
        );
    }

    private static String messageOf(Throwable e) {
        String message = e.getMessage();
        return message == null ? e.getClass().getSimpleName() : message;
    }

    private static String stopReasonWire(StopReason reason) {
        return reason.name().toLowerCase(java.util.Locale.ROOT);
    }

    public record PromptDelivery(String promptId, String delivery, int position) {
    }
}
