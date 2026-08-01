package dev.jcodeforge.bridge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.agent.AgentConfig;
import dev.jcodeforge.agent.ProjectInstructionLoader;
import dev.jcodeforge.agent.SystemPromptFactory;
import dev.jcodeforge.model.ModelCatalog;
import dev.jcodeforge.model.ModelClient;
import dev.jcodeforge.model.ModelDescriptor;
import dev.jcodeforge.model.ReasoningEffort;
import dev.jcodeforge.permission.ModePermissionPolicy;
import dev.jcodeforge.permission.PermissionMode;
import dev.jcodeforge.permission.PermissionResponse;
import dev.jcodeforge.process.ProcessRunner;
import dev.jcodeforge.session.JsonlSessionStore;
import dev.jcodeforge.session.QueuedPrompt;
import dev.jcodeforge.session.SessionStoreException;
import dev.jcodeforge.session.StoredSession;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolRegistry;
import dev.jcodeforge.tools.builtin.BashTool;
import dev.jcodeforge.tools.builtin.EditFileTool;
import dev.jcodeforge.tools.builtin.GlobTool;
import dev.jcodeforge.tools.builtin.GrepTool;
import dev.jcodeforge.tools.builtin.ReadFileTool;
import dev.jcodeforge.tools.builtin.WriteFileTool;
import dev.jcodeforge.workspace.ReadLedger;
import dev.jcodeforge.workspace.Workspace;
import dev.jcodeforge.workspace.WorkspaceException;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The NDJSON Bridge Host. Swift launches this as a child {@code java} process
 * and exchanges one JSON object per line over stdin/stdout. No picocli, JLine,
 * JNI, or local HTTP port: just structured events consumable directly by SwiftUI.
 *
 * <p>One host manages many sessions. Each session runs on its own virtual-thread
 * executor so turns are serial within a session while multiple sessions run
 * concurrently. The blocking permission prompter is bridged to an async UI via
 * futures completed by {@code permission.respond}.</p>
 */
public final class BridgeHost {
    private final ModelClientFactory factory;
    private final BridgeCodec codec = new BridgeCodec();
    private final BridgeEventWriter writer;
    private final BufferedReader reader;
    private final ProcessRunner processRunner = new ProcessRunner();
    private final DiffService diffService = new DiffService(processRunner);
    private final RuntimeDiagnostics diagnostics = new RuntimeDiagnostics(processRunner);
    private final WorkspaceIndexService workspaceIndex = new WorkspaceIndexService(codec.mapper());
    private final Map<String, Workspace> projects = new ConcurrentHashMap<>();
    private final Map<String, BridgeSession> sessions = new ConcurrentHashMap<>();

    private volatile boolean initialized;
    private volatile BridgeConfig config;
    private volatile ModelClient modelClient;

    public BridgeHost(ModelClientFactory factory, InputStream in, PrintStream out) {
        this.factory = factory;
        this.reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        this.writer = new BridgeEventWriter(out, codec);
    }

    public static void main(String[] args) {
        PrintStream stdout = new PrintStream(System.out, true, StandardCharsets.UTF_8);
        new BridgeHost(ModelClientFactory.defaultFactory(), System.in, stdout).run();
    }

    public void run() {
        try {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    BridgeEnvelope env = codec.decode(line);
                    dispatch(env);
                } catch (RuntimeException | JsonProcessingException e) {
                    // A malformed line must not take down the host: reply with a
                    // bad_request error and keep reading. JsonProcessingException
                    // is checked and would otherwise be caught by the outer
                    // IOException handler and trigger shutdown.
                    writer.error(null, null, "bad_request",
                            "Malformed bridge message: " + e.getMessage(), null);
                }
            }
        } catch (IOException e) {
            // stdin closed: fall through to shutdown
        } finally {
            shutdown();
        }
    }

    private void dispatch(BridgeEnvelope env) {
        String requestId = env.requestId();
        try {
            switch (env.type()) {
                case BridgeProtocol.REQ_INITIALIZE -> handleInitialize(env, requestId);
                case BridgeProtocol.REQ_PROJECT_OPEN -> requireInit(env, requestId, this::handleProjectOpen);
                case BridgeProtocol.REQ_PROJECT_CLOSE -> requireInit(env, requestId, this::handleProjectClose);
                case BridgeProtocol.REQ_SESSION_CREATE -> requireInit(env, requestId, this::handleSessionCreate);
                case BridgeProtocol.REQ_SESSION_LIST -> requireInit(env, requestId, this::handleSessionList);
                case BridgeProtocol.REQ_SESSION_RESUME -> requireInit(env, requestId, this::handleSessionResume);
                case BridgeProtocol.REQ_SESSION_CLOSE -> requireInit(env, requestId, this::handleSessionClose);
                case BridgeProtocol.REQ_SESSION_DELETE -> requireInit(env, requestId, this::handleSessionDelete);
                case BridgeProtocol.REQ_SESSION_CANCEL -> requireInit(env, requestId, this::handleSessionCancel);
                case BridgeProtocol.REQ_SESSION_RETRY -> requireInit(env, requestId, this::handleSessionRetry);
                case BridgeProtocol.REQ_SESSION_CLEAR -> requireInit(env, requestId, this::handleSessionClear);
                case BridgeProtocol.REQ_PROMPT_SUBMIT -> requireInit(env, requestId, this::handlePromptSubmit);
                case BridgeProtocol.REQ_PROMPT_STEER -> requireInit(env, requestId, this::handlePromptSteer);
                case BridgeProtocol.REQ_PROMPT_ENQUEUE -> requireInit(env, requestId, this::handlePromptEnqueue);
                case BridgeProtocol.REQ_PROMPT_QUEUE_UPDATE ->
                        requireInit(env, requestId, this::handlePromptQueueUpdate);
                case BridgeProtocol.REQ_PROMPT_QUEUE_REMOVE ->
                        requireInit(env, requestId, this::handlePromptQueueRemove);
                case BridgeProtocol.REQ_PROMPT_QUEUE_MOVE ->
                        requireInit(env, requestId, this::handlePromptQueueMove);
                case BridgeProtocol.REQ_PROMPT_QUEUE_RESUME ->
                        requireInit(env, requestId, this::handlePromptQueueResume);
                case BridgeProtocol.REQ_PERMISSION_RESPOND -> requireInit(env, requestId, this::handlePermissionRespond);
                case BridgeProtocol.REQ_MODEL_LIST -> requireInit(env, requestId, this::handleModelList);
                case BridgeProtocol.REQ_MODEL_SELECT -> requireInit(env, requestId, this::handleModelSelect);
                case BridgeProtocol.REQ_REASONING_SET -> requireInit(env, requestId, this::handleReasoningSet);
                case BridgeProtocol.REQ_THINKING_SET -> requireInit(env, requestId, this::handleThinkingSet);
                case BridgeProtocol.REQ_PERMISSION_MODE_SET ->
                        requireInit(env, requestId, this::handlePermissionModeSet);
                case BridgeProtocol.REQ_DIFF_SNAPSHOT -> requireInit(env, requestId, this::handleDiffSnapshot);
                case BridgeProtocol.REQ_RUNTIME_DIAGNOSE -> requireInit(env, requestId, this::handleRuntimeDiagnose);
                case BridgeProtocol.REQ_PROJECT_FILES_LIST ->
                        requireInit(env, requestId, this::handleProjectFilesList);
                default -> writer.error(requestId, null, "unknown_request",
                        "Unknown request type: " + env.type(), null);
            }
        } catch (RuntimeException e) {
            String sessionId = env.sessionId();
            writer.error(requestId, sessionId, "request_failed",
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null);
        }
    }

    private void requireInit(BridgeEnvelope env, String requestId, Handler handler) {
        if (!initialized) {
            writer.error(requestId, env.sessionId(), "not_initialized",
                    "Bridge host has not received initialize yet", null);
            return;
        }
        handler.handle(env, requestId);
    }

    @FunctionalInterface
    private interface Handler {
        void handle(BridgeEnvelope env, String requestId);
    }

    // ---- handlers -------------------------------------------------------

    private void handleInitialize(BridgeEnvelope env, String requestId) {
        BridgeConfig parsed;
        try {
            parsed = BridgeConfig.fromPayload(payload(env));
        } catch (RuntimeException e) {
            writer.error(requestId, null, "invalid_config",
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null);
            return;
        }
        if (initialized) {
            closeAllSessions();
            closeModelClient();
        }
        config = parsed;
        modelClient = factory.create(parsed);
        initialized = true;

        ObjectNode result = writer.mapper().createObjectNode();
        result.put("protocolVersion", BridgeProtocol.PROTOCOL_VERSION);
        result.put("provider", parsed.provider().cliValue());
        result.put("model", parsed.model());
        ArrayNode caps = result.putArray("capabilities");
        caps.add("streaming")
                .add("permissions")
                .add("diff")
                .add("session_resume")
                .add("model_catalog")
                .add("prompt_steer")
                .add("prompt_queue")
                .add("workspace_index");
        result.set("runtime", diagnostics.snapshot(null));
        writer.result(requestId, result);
    }

    private void handleProjectOpen(BridgeEnvelope env, String requestId) {
        String projectId = text(env, BridgeProtocol.FIELD_PROJECT_ID);
        String workspacePath = text(env, BridgeProtocol.FIELD_WORKSPACE);
        if (projectId.isBlank() || workspacePath.isBlank()) {
            writer.error(requestId, null, "invalid_argument",
                    "project.open requires projectId and workspace", null);
            return;
        }
        Workspace workspace;
        try {
            workspace = new Workspace(Path.of(workspacePath));
        } catch (WorkspaceException e) {
            writer.error(requestId, null, "workspace_error", e.getMessage(), null);
            return;
        }
        projects.put(projectId, workspace);
        ObjectNode result = writer.mapper().createObjectNode();
        result.put(BridgeProtocol.FIELD_PROJECT_ID, projectId);
        result.put(BridgeProtocol.FIELD_WORKSPACE, workspace.root().toString());
        writer.result(requestId, result);
    }

    private void handleProjectClose(BridgeEnvelope env, String requestId) {
        String projectId = text(env, BridgeProtocol.FIELD_PROJECT_ID);
        Workspace removed = projects.remove(projectId);
        closeSessionsInProject(projectId);
        ObjectNode result = writer.mapper().createObjectNode();
        result.put(BridgeProtocol.FIELD_PROJECT_ID, projectId);
        result.put("closed", removed != null);
        writer.result(requestId, result);
    }

    private void handleSessionCreate(BridgeEnvelope env, String requestId) {
        String projectId = text(env, BridgeProtocol.FIELD_PROJECT_ID);
        Workspace workspace = projects.get(projectId);
        if (workspace == null) {
            writer.error(requestId, null, "unknown_project",
                    "Unknown project: " + projectId + ". Call project.open first.", null);
            return;
        }
        String provider = config.provider().cliValue();
        String model = config.model();
        JsonlSessionStore store = new JsonlSessionStore(workspace);
        StoredSession stored = store.start(provider, model);
        BridgeSession session = buildSession(stored.state().id(), projectId, workspace, stored, model);
        sessions.put(session.sessionId(), session);
        ObjectNode result = writer.mapper().createObjectNode();
        result.put(BridgeProtocol.FIELD_SESSION_ID, session.sessionId());
        result.put(BridgeProtocol.FIELD_PROJECT_ID, projectId);
        result.put("provider", provider);
        result.put("model", model);
        result.put("messageCount", 0);
        addQueueToResult(result, session);
        writer.result(requestId, result);
        session.emitInitialState();
    }

    private void handleSessionList(BridgeEnvelope env, String requestId) {
        String projectId = text(env, BridgeProtocol.FIELD_PROJECT_ID);
        Workspace workspace = projects.get(projectId);
        if (workspace == null) {
            writer.error(requestId, null, "unknown_project",
                    "Unknown project: " + projectId, null);
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                ObjectNode result = writer.mapper().createObjectNode();
                ArrayNode sessionsNode = result.putArray("sessions");
                for (WorkspaceIndexService.SessionSummary summary : workspaceIndex.sessions(workspace)) {
                    ObjectNode item = sessionsNode.addObject();
                    item.put(BridgeProtocol.FIELD_SESSION_ID, summary.id());
                    item.put("transcriptPath", summary.transcript().toString());
                    item.put("updatedAt", summary.updatedAt().toString());
                    item.put("title", summary.title());
                }
                writer.result(requestId, result);
            } catch (RuntimeException e) {
                writer.error(requestId, null, "session_list_failed", messageOf(e), null);
            }
        });
    }

    private void handleSessionResume(BridgeEnvelope env, String requestId) {
        String projectId = text(env, BridgeProtocol.FIELD_PROJECT_ID);
        String sessionId = text(env, BridgeProtocol.FIELD_SESSION_ID);
        Workspace workspace = projects.get(projectId);
        if (workspace == null) {
            writer.error(requestId, null, "unknown_project",
                    "Unknown project: " + projectId, null);
            return;
        }
        JsonlSessionStore store = new JsonlSessionStore(workspace);
        StoredSession stored;
        try {
            stored = sessionId.isBlank() ? store.resumeLatest() : store.resume(sessionId);
        } catch (SessionStoreException e) {
            String code = e.getMessage() != null && e.getMessage().contains("already open")
                    ? "in_use" : "session_not_found";
            writer.error(requestId, null, code, e.getMessage(), null);
            return;
        }
        String model = stored.state().model();
        BridgeSession session = buildSession(stored.state().id(), projectId, workspace, stored, model);
        sessions.put(session.sessionId(), session);
        ObjectNode result = writer.mapper().createObjectNode();
        result.put(BridgeProtocol.FIELD_SESSION_ID, session.sessionId());
        result.put(BridgeProtocol.FIELD_PROJECT_ID, projectId);
        result.put("provider", stored.state().provider());
        result.put("model", model);
        result.put("messageCount", stored.state().history().size());
        result.put("resumed", true);
        addQueueToResult(result, session);
        writer.result(requestId, result);
        session.emitInitialState();
    }

    private void handleSessionCancel(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        session.cancel();
        ObjectNode result = writer.mapper().createObjectNode();
        result.put("cancelled", true);
        writer.result(requestId, result);
    }

    private void handleSessionClose(BridgeEnvelope env, String requestId) {
        String sessionId = env.sessionId() != null
                ? env.sessionId()
                : text(env, BridgeProtocol.FIELD_SESSION_ID);
        if (sessionId == null || sessionId.isBlank()) {
            writer.error(requestId, null, "invalid_argument",
                    "session.close requires sessionId", null);
            return;
        }
        BridgeSession session = sessions.remove(sessionId);
        Thread.startVirtualThread(() -> {
            try {
                if (session != null) {
                    session.close();
                }
                ObjectNode result = writer.mapper().createObjectNode();
                result.put("closed", session != null);
                writer.result(requestId, result);
            } catch (RuntimeException error) {
                writer.error(requestId, sessionId, "session_close_failed", messageOf(error), null);
            }
        });
    }

    private void handleSessionDelete(BridgeEnvelope env, String requestId) {
        String projectId = text(env, BridgeProtocol.FIELD_PROJECT_ID);
        String sessionId = env.sessionId() != null
                ? env.sessionId()
                : text(env, BridgeProtocol.FIELD_SESSION_ID);
        Workspace workspace = projects.get(projectId);
        if (workspace == null) {
            writer.error(requestId, sessionId, "unknown_project",
                    "Unknown project: " + projectId, null);
            return;
        }
        if (sessionId == null || sessionId.isBlank()) {
            writer.error(requestId, null, "invalid_argument",
                    "session.delete requires sessionId", null);
            return;
        }

        // Remove first so no new request can reach the session while its worker
        // and journal are being shut down. The potentially blocking close and
        // filesystem operation run on a virtual thread, never on the stdin
        // dispatch loop that must remain responsive to other sessions.
        BridgeSession session = sessions.remove(sessionId);
        Thread.startVirtualThread(() -> {
            try {
                if (session != null) {
                    session.close();
                }
                boolean deleted = new JsonlSessionStore(workspace).delete(sessionId);
                ObjectNode result = writer.mapper().createObjectNode();
                result.put("deleted", deleted);
                writer.result(requestId, result);
            } catch (RuntimeException error) {
                writer.error(requestId, sessionId, "session_delete_failed", messageOf(error), null);
            }
        });
    }

    private void handleSessionRetry(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        session.retryPrompt();
        writer.result(requestId, writer.mapper().createObjectNode().put("ok", true));
    }

    private void handleSessionClear(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        session.clearHistory();
        writer.result(requestId, writer.mapper().createObjectNode().put("ok", true));
    }

    private void handlePromptSubmit(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        String text = promptText(env, requestId, session);
        if (text == null) {
            return;
        }
        session.submitPrompt(text);
        ObjectNode ack = writer.mapper().createObjectNode();
        ack.put("accepted", true);
        writer.result(requestId, ack);
    }

    private void handlePromptSteer(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        String text = promptText(env, requestId, session);
        if (text == null) {
            return;
        }
        BridgeSession.PromptDelivery delivery = session.steerPrompt(text);
        writer.result(requestId, deliveryResult(delivery));
    }

    private void handlePromptEnqueue(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        String text = promptText(env, requestId, session);
        if (text == null) {
            return;
        }
        BridgeSession.PromptDelivery delivery = session.enqueuePrompt(text);
        writer.result(requestId, deliveryResult(delivery));
    }

    private void handlePromptQueueUpdate(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        String promptId = text(env, BridgeProtocol.FIELD_PROMPT_ID);
        String promptText = payload(env).path(BridgeProtocol.FIELD_TEXT).asText("");
        if (promptId.isBlank() || promptText.isBlank()) {
            writer.error(requestId, session.sessionId(), "invalid_argument",
                    "prompt.queue.update requires promptId and non-blank text", null);
            return;
        }
        boolean updated = session.updateQueuedPrompt(promptId, promptText);
        ObjectNode result = writer.mapper().createObjectNode();
        result.put("updated", updated);
        writer.result(requestId, result);
    }

    private void handlePromptQueueRemove(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        String promptId = text(env, BridgeProtocol.FIELD_PROMPT_ID);
        if (promptId.isBlank()) {
            writer.error(requestId, session.sessionId(), "invalid_argument",
                    "prompt.queue.remove requires promptId", null);
            return;
        }
        ObjectNode result = writer.mapper().createObjectNode();
        result.put("removed", session.removeQueuedPrompt(promptId));
        writer.result(requestId, result);
    }

    private void handlePromptQueueMove(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        String promptId = text(env, BridgeProtocol.FIELD_PROMPT_ID);
        JsonNode rawIndex = payload(env).get(BridgeProtocol.FIELD_INDEX);
        if (promptId.isBlank() || rawIndex == null || !rawIndex.canConvertToInt()) {
            writer.error(requestId, session.sessionId(), "invalid_argument",
                    "prompt.queue.move requires promptId and integer index", null);
            return;
        }
        ObjectNode result = writer.mapper().createObjectNode();
        result.put("moved", session.moveQueuedPrompt(promptId, rawIndex.asInt()));
        writer.result(requestId, result);
    }

    private void handlePromptQueueResume(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        session.resumeQueue();
        writer.result(requestId, writer.mapper().createObjectNode().put("resumed", true));
    }

    private void handlePermissionRespond(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        String permissionId = text(env, BridgeProtocol.FIELD_PERMISSION_ID);
        String responseText = text(env, BridgeProtocol.FIELD_RESPONSE);
        PermissionResponse response;
        try {
            response = BridgePermissionPrompter.parseResponse(responseText);
        } catch (RuntimeException e) {
            writer.error(requestId, session.sessionId(), "invalid_argument", e.getMessage(), null);
            return;
        }
        boolean resolved = session.respondPermission(permissionId, response);
        ObjectNode result = writer.mapper().createObjectNode();
        result.put("resolved", resolved);
        writer.result(requestId, result);
    }

    private void handleModelList(BridgeEnvelope env, String requestId) {
        Thread.startVirtualThread(() -> {
            try {
                ObjectNode result = writer.mapper().createObjectNode();
                ArrayNode models = result.putArray("models");
                ModelClient client = modelClient;
                if (client instanceof ModelCatalog catalog) {
                    for (ModelDescriptor descriptor : catalog.listModels()) {
                        ObjectNode model = models.addObject();
                        model.put("id", descriptor.id());
                        model.put("displayName", descriptor.displayName());
                        model.put("contextWindow", descriptor.contextWindow());
                        model.put("createdAt", descriptor.createdAt());
                    }
                }
                writer.result(requestId, result);
            } catch (RuntimeException e) {
                writer.error(requestId, null, "model_list_failed",
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null);
            }
        });
    }

    private void handleModelSelect(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        String model = text(env, BridgeProtocol.FIELD_MODEL);
        if (model.isBlank()) {
            writer.error(requestId, session.sessionId(), "invalid_argument", "model must not be blank", null);
            return;
        }
        session.switchModel(model);
        writer.result(requestId, writer.mapper().createObjectNode().put("ok", true));
    }

    private void handleReasoningSet(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        ReasoningEffort effort = ReasoningEffort.parse(text(env, BridgeProtocol.FIELD_REASONING));
        session.switchReasoning(effort);
        writer.result(requestId, writer.mapper().createObjectNode().put("ok", true));
    }

    private void handleThinkingSet(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        boolean visible = payload(env).path(BridgeProtocol.FIELD_THINKING_VISIBLE).asBoolean(false);
        session.setThinkingVisible(visible);
        writer.result(requestId, writer.mapper().createObjectNode().put("ok", true));
    }

    private void handlePermissionModeSet(BridgeEnvelope env, String requestId) {
        BridgeSession session = requireSession(env, requestId);
        if (session == null) {
            return;
        }
        PermissionMode mode = PermissionMode.parse(text(env, BridgeProtocol.FIELD_PERMISSION_MODE));
        session.switchPermissionMode(mode);
        writer.result(requestId, writer.mapper().createObjectNode().put("ok", true));
    }

    private void handleDiffSnapshot(BridgeEnvelope env, String requestId) {
        String projectId = text(env, BridgeProtocol.FIELD_PROJECT_ID);
        Workspace workspace = projects.get(projectId);
        String sessionId = env.sessionId();
        if (workspace == null && sessionId != null && !sessionId.isBlank()) {
            BridgeSession session = sessions.get(sessionId);
            if (session != null) {
                workspace = projects.get(session.projectId());
            }
        }
        final Workspace ws = workspace;
        Thread.startVirtualThread(() -> {
            try {
                writer.result(requestId, diffService.snapshot(ws));
            } catch (RuntimeException e) {
                writer.error(requestId, env.sessionId(), "diff_failed",
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null);
            }
        });
    }

    private void handleRuntimeDiagnose(BridgeEnvelope env, String requestId) {
        String projectId = text(env, BridgeProtocol.FIELD_PROJECT_ID);
        Workspace workspace = projectId.isBlank() ? null : projects.get(projectId);
        final Workspace ws = workspace;
        Thread.startVirtualThread(() -> {
            try {
                ObjectNode result = writer.mapper().createObjectNode();
                result.set("runtime", diagnostics.snapshot(ws));
                writer.result(requestId, result);
            } catch (RuntimeException e) {
                writer.error(requestId, null, "diagnostics_failed",
                        e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(), null);
            }
        });
    }

    private void handleProjectFilesList(BridgeEnvelope env, String requestId) {
        String projectId = text(env, BridgeProtocol.FIELD_PROJECT_ID);
        Workspace workspace = projects.get(projectId);
        if (workspace == null) {
            writer.error(requestId, null, "unknown_project",
                    "Unknown project: " + projectId, null);
            return;
        }
        int limit = payload(env).path("limit").asInt(6_000);
        Thread.startVirtualThread(() -> {
            try {
                ObjectNode result = writer.mapper().createObjectNode();
                ArrayNode files = result.putArray("files");
                workspaceIndex.files(workspace, limit).forEach(files::add);
                writer.result(requestId, result);
            } catch (RuntimeException e) {
                writer.error(requestId, null, "project_files_failed", messageOf(e), null);
            }
        });
    }

    private String promptText(
            BridgeEnvelope env,
            String requestId,
            BridgeSession session
    ) {
        String value = payload(env).path(BridgeProtocol.FIELD_TEXT).asText("");
        if (value.isBlank()) {
            writer.error(requestId, session.sessionId(), "invalid_argument",
                    "prompt text must not be blank", null);
            return null;
        }
        return value;
    }

    private ObjectNode deliveryResult(BridgeSession.PromptDelivery delivery) {
        ObjectNode result = writer.mapper().createObjectNode();
        result.put("accepted", true);
        result.put(BridgeProtocol.FIELD_PROMPT_ID, delivery.promptId());
        result.put("delivery", delivery.delivery());
        if (delivery.position() >= 0) {
            result.put("position", delivery.position());
        }
        return result;
    }

    private static String messageOf(RuntimeException error) {
        return error.getMessage() == null
                ? error.getClass().getSimpleName()
                : error.getMessage();
    }

    private void addQueueToResult(ObjectNode result, BridgeSession session) {
        result.put("queuePaused", session.queuePaused());
        ArrayNode prompts = result.putArray("queuedPrompts");
        for (QueuedPrompt prompt : session.queuedPrompts()) {
            ObjectNode item = prompts.addObject();
            item.put(BridgeProtocol.FIELD_PROMPT_ID, prompt.id());
            item.put(BridgeProtocol.FIELD_TEXT, prompt.text());
            item.put("createdAt", prompt.createdAt().toString());
        }
    }

    // ---- wiring ---------------------------------------------------------

    private BridgeSession buildSession(
            String sessionId,
            String projectId,
            Workspace workspace,
            StoredSession stored,
            String model
    ) {
        String instructions = new ProjectInstructionLoader().load(workspace);
        String systemPrompt = new SystemPromptFactory()
                .create(workspace, config.permissionMode(), instructions);
        AgentConfig agentConfig = new AgentConfig(
                model,
                config.maxTokens(),
                config.maxTurns(),
                systemPrompt,
                config.reasoningEffort()
        );
        ToolRegistry tools = createTools();
        ToolContext toolContext = new ToolContext(
                workspace,
                new ReadLedger(),
                processRunner,
                Duration.ofSeconds(30)
        );
        PermissionMode mode = config.permissionMode();
        return new BridgeSession(
                sessionId,
                projectId,
                writer,
                workspace,
                stored,
                agentConfig,
                modelClient,
                tools,
                toolContext,
                new ModePermissionPolicy(mode),
                config.thinkingVisible()
        );
    }

    private static ToolRegistry createTools() {
        return new ToolRegistry()
                .register(new ReadFileTool())
                .register(new GlobTool())
                .register(new GrepTool())
                .register(new EditFileTool())
                .register(new WriteFileTool())
                .register(new BashTool());
    }

    private BridgeSession requireSession(BridgeEnvelope env, String requestId) {
        String sessionId = env.sessionId() != null ? env.sessionId() : text(env, BridgeProtocol.FIELD_SESSION_ID);
        BridgeSession session = sessions.get(sessionId);
        if (session == null) {
            writer.error(requestId, sessionId, "unknown_session",
                    "Unknown session: " + sessionId, null);
        }
        return session;
    }

    private static JsonNode payload(BridgeEnvelope env) {
        JsonNode payload = env.payload();
        return payload == null || payload.isNull() ? MissingNode.getInstance() : payload;
    }

    private static String text(BridgeEnvelope env, String field) {
        JsonNode payload = env.payload();
        if (payload == null || payload.isMissingNode() || payload.isNull()) {
            return "";
        }
        JsonNode value = payload.get(field);
        return value != null && value.isTextual() ? value.asText() : "";
    }

    private void closeAllSessions() {
        for (BridgeSession session : sessions.values()) {
            try {
                session.close();
            } catch (RuntimeException ignored) {
                // Continue releasing all other sessions during reinitialize/shutdown.
            }
        }
        sessions.clear();
    }

    private void closeSessionsInProject(String projectId) {
        var projectSessions = sessions.values().stream()
                .filter(session -> projectId.equals(session.projectId()))
                .toList();
        for (BridgeSession session : projectSessions) {
            if (sessions.remove(session.sessionId(), session)) {
                try {
                    session.close();
                } catch (RuntimeException ignored) {
                    // Continue releasing all other sessions in the workspace.
                }
            }
        }
    }

    private void closeModelClient() {
        if (modelClient != null) {
            try {
                modelClient.close();
            } catch (RuntimeException ignored) {
                // Best effort.
            }
            modelClient = null;
        }
    }

    private void shutdown() {
        closeAllSessions();
        closeModelClient();
        workspaceIndex.close();
        processRunner.close();
    }
}
