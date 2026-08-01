package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.agent.AgentEventListener;
import dev.jcodeforge.agent.CancelledException;
import dev.jcodeforge.agent.SteeringPrompt;
import dev.jcodeforge.model.ModelRetry;
import dev.jcodeforge.model.ToolCallBlock;
import dev.jcodeforge.tools.ToolExecutionResult;
import dev.jcodeforge.workspace.Workspace;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.LongSupplier;

/**
 * Translates {@link AgentEventListener} callbacks into NDJSON session events.
 * Runs on the session's dedicated virtual thread; the {@link BridgeEventWriter}
 * serializes output so concurrent sessions stay coherent.
 */
public final class BridgeEventListener implements AgentEventListener {
    private static final int MAX_OUTPUT_CHARS = 16 * 1024;
    private static final long STREAM_FLUSH_INTERVAL_NANOS = 33_000_000L;
    private static final int STREAM_FLUSH_CHARS = 512;

    private final String sessionId;
    private final String projectId;
    private final BridgeEventWriter writer;
    private final LongSupplier nextSequence;
    private final Workspace workspace;
    private final LongSupplier nanoTime;
    private final long streamFlushIntervalNanos;
    private final int streamFlushChars;
    private volatile boolean thinkingVisible;
    private final ConcurrentMap<String, Long> toolStartNanos = new ConcurrentHashMap<>();
    private final Object streamLock = new Object();
    private final StringBuilder pendingStream = new StringBuilder();
    private StreamKind lastStreamKind;
    private long lastStreamFlushNanos;

    private enum StreamKind {
        TEXT(BridgeProtocol.EV_STREAM_TEXT_DELTA),
        THINKING(BridgeProtocol.EV_STREAM_THINKING_DELTA);

        private final String eventType;

        StreamKind(String eventType) {
            this.eventType = eventType;
        }
    }

    public BridgeEventListener(
            String sessionId,
            String projectId,
            BridgeEventWriter writer,
            LongSupplier nextSequence,
            Workspace workspace,
            boolean thinkingVisible
    ) {
        this(
                sessionId,
                projectId,
                writer,
                nextSequence,
                workspace,
                thinkingVisible,
                System::nanoTime,
                STREAM_FLUSH_INTERVAL_NANOS,
                STREAM_FLUSH_CHARS
        );
    }

    BridgeEventListener(
            String sessionId,
            String projectId,
            BridgeEventWriter writer,
            LongSupplier nextSequence,
            Workspace workspace,
            boolean thinkingVisible,
            LongSupplier nanoTime,
            long streamFlushIntervalNanos,
            int streamFlushChars
    ) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.projectId = projectId;
        this.writer = Objects.requireNonNull(writer, "writer");
        this.nextSequence = Objects.requireNonNull(nextSequence, "nextSequence");
        this.workspace = workspace;
        this.thinkingVisible = thinkingVisible;
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        this.streamFlushIntervalNanos = streamFlushIntervalNanos;
        this.streamFlushChars = streamFlushChars;
    }

    public void setThinkingVisible(boolean visible) {
        synchronized (streamLock) {
            if (!visible && thinkingVisible) {
                flushPendingStreamLocked();
                lastStreamKind = null;
            }
            this.thinkingVisible = visible;
        }
    }

    public boolean thinkingVisible() {
        return thinkingVisible;
    }

    @Override
    public void onAssistantTextDelta(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        appendStream(StreamKind.TEXT, text);
    }

    @Override
    public void onAssistantThinkingDelta(String thinking) {
        if (thinking == null || thinking.isEmpty()) {
            return;
        }
        appendStream(StreamKind.THINKING, thinking);
    }

    @Override
    public void onAssistantTextComplete() {
        flushBeforeBoundary();
    }

    @Override
    public void onToolStart(ToolCallBlock call, String description) {
        toolStartNanos.put(call.id(), System.nanoTime());
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put("toolCallId", call.id());
        payload.put("name", call.name());
        payload.set("input", call.input());
        payload.put("description", description == null ? call.name() : description);
        if (workspace != null) {
            payload.put("workingDirectory", workspace.root().toString());
        }
        emitAfterStream(BridgeProtocol.EV_TOOL_STARTED, payload);
    }

    @Override
    public void onToolFinish(ToolCallBlock call, ToolExecutionResult result) {
        Long startNanos = toolStartNanos.remove(call.id());
        long durationMs = startNanos == null ? 0L : Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put("toolCallId", call.id());
        payload.put("name", call.name());
        payload.put("success", result.success());
        payload.put("durationMs", durationMs);
        String output = result.output();
        boolean truncated = output.length() > MAX_OUTPUT_CHARS;
        payload.put("output", truncated ? output.substring(0, MAX_OUTPUT_CHARS) : output);
        payload.put("truncated", truncated);
        if (!result.success()) {
            payload.put("error", true);
        }
        emitAfterStream(BridgeProtocol.EV_TOOL_COMPLETED, payload);
    }

    @Override
    public void onModelRetry(ModelRetry retry) {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put("severity", "warn");
        payload.put("code", "model_retry");
        payload.put("retryNumber", retry.retryNumber());
        payload.put("maxRetries", retry.maxRetries());
        payload.put("delayMs", retry.delay().toMillis());
        payload.put("message", retry.reason());
        emitAfterStream(BridgeProtocol.EV_ERROR, payload);
    }

    @Override
    public void onSteerApplied(SteeringPrompt prompt) {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put(BridgeProtocol.FIELD_PROMPT_ID, prompt.id());
        payload.put(BridgeProtocol.FIELD_TEXT, prompt.text());
        emitAfterStream(BridgeProtocol.EV_PROMPT_STEER_APPLIED, payload);
    }

    @Override
    public void onStatus(String message) {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put("severity", "info");
        payload.put("code", "status");
        payload.put("message", message);
        emitAfterStream(BridgeProtocol.EV_ERROR, payload);
    }

    /**
     * Allows the session to flag a non-cancel failure as a session-level error
     * (the agent loop itself does not emit one).
     */
    public void emitFailure(String code, String message) {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put("severity", "error");
        payload.put("code", code == null ? "agent_error" : code);
        payload.put("message", message);
        emitAfterStream(BridgeProtocol.EV_ERROR, payload);
    }

    public void emitCancelled() {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put("severity", "info");
        payload.put("code", CancelledException.class.getSimpleName());
        payload.put("message", "Turn cancelled. Type a new message to redirect the agent - it keeps the prior context.");
        emitAfterStream(BridgeProtocol.EV_ERROR, payload);
    }

    private void appendStream(StreamKind kind, String delta) {
        synchronized (streamLock) {
            if (kind == StreamKind.THINKING && !thinkingVisible) {
                return;
            }
            long now = nanoTime.getAsLong();
            if (lastStreamKind != kind) {
                flushPendingStreamLocked();
                emitStreamLocked(kind, delta);
                lastStreamKind = kind;
                lastStreamFlushNanos = now;
                return;
            }

            pendingStream.append(delta);
            if (pendingStream.length() >= streamFlushChars
                    || now - lastStreamFlushNanos >= streamFlushIntervalNanos) {
                flushPendingStreamLocked();
                lastStreamFlushNanos = now;
            }
        }
    }

    private void flushBeforeBoundary() {
        synchronized (streamLock) {
            flushPendingStreamLocked();
            lastStreamKind = null;
        }
    }

    private void emitAfterStream(String type, JsonNode payload) {
        synchronized (streamLock) {
            flushPendingStreamLocked();
            lastStreamKind = null;
            emitDirect(type, payload);
        }
    }

    private void flushPendingStreamLocked() {
        if (lastStreamKind == null || pendingStream.isEmpty()) {
            return;
        }
        String delta = pendingStream.toString();
        pendingStream.setLength(0);
        emitStreamLocked(lastStreamKind, delta);
        lastStreamFlushNanos = nanoTime.getAsLong();
    }

    private void emitStreamLocked(StreamKind kind, String delta) {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put(BridgeProtocol.FIELD_DELTA, delta);
        emitDirect(kind.eventType, payload);
    }

    private void emitDirect(String type, JsonNode payload) {
        writer.sessionEvent(type, projectId, sessionId, nextSequence.getAsLong(), payload);
    }
}
