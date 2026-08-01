package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.permission.PermissionPrompter;
import dev.jcodeforge.permission.PermissionResponse;
import dev.jcodeforge.tools.Tool;
import dev.jcodeforge.tools.ToolRisk;
import dev.jcodeforge.workspace.Workspace;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Bridges the blocking {@link PermissionPrompter} contract to an async UI.
 * {@link #request(Tool, JsonNode)} emits {@code permission.requested} and blocks
 * the session virtual thread on a future; {@link #respond(String, PermissionResponse)}
 * (called from the reader thread when the UI answers) completes it.
 */
public final class BridgePermissionPrompter implements PermissionPrompter {
    private final String sessionId;
    private final String projectId;
    private final BridgeEventWriter writer;
    private final LongSupplier nextSequence;
    private final Workspace workspace;
    private final Runnable onWaitingApproval;
    private final Runnable onResumed;
    private final AtomicLong permissionCounter = new AtomicLong();
    private final ConcurrentMap<String, CompletableFuture<PermissionResponse>> pending =
            new ConcurrentHashMap<>();

    public BridgePermissionPrompter(
            String sessionId,
            String projectId,
            BridgeEventWriter writer,
            LongSupplier nextSequence,
            Workspace workspace,
            Runnable onWaitingApproval,
            Runnable onResumed
    ) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.projectId = projectId;
        this.writer = Objects.requireNonNull(writer, "writer");
        this.nextSequence = Objects.requireNonNull(nextSequence, "nextSequence");
        this.workspace = workspace;
        this.onWaitingApproval = onWaitingApproval;
        this.onResumed = onResumed;
    }

    @Override
    public PermissionResponse request(Tool tool, JsonNode input) {
        Objects.requireNonNull(tool, "tool");
        String permissionId = sessionId + "-perm-" + permissionCounter.incrementAndGet();
        CompletableFuture<PermissionResponse> future = new CompletableFuture<>();
        pending.put(permissionId, future);

        emitRequested(permissionId, tool, input);
        if (onWaitingApproval != null) {
            onWaitingApproval.run();
        }

        PermissionResponse response;
        try {
            response = future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            // Session thread interrupted (e.g. turn cancelled): deny so the
            // agent loop does not proceed against the user's intent.
            response = PermissionResponse.DENY_ONCE;
        } catch (ExecutionException e) {
            // Resolver task failed unexpectedly: fail closed to be safe.
            response = PermissionResponse.DENY_ONCE;
        }
        pending.remove(permissionId);
        emitResolved(permissionId, response);
        if (onResumed != null) {
            onResumed.run();
        }
        return response;
    }

    public boolean respond(String permissionId, PermissionResponse response) {
        CompletableFuture<PermissionResponse> future = pending.get(permissionId);
        if (future == null) {
            return false;
        }
        return future.complete(response);
    }

    /** Deny any still-pending requests, e.g. when a session is cancelled. */
    public void denyAllPending() {
        pending.values().forEach(future -> future.complete(PermissionResponse.DENY_ONCE));
    }

    private void emitRequested(String permissionId, Tool tool, JsonNode input) {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put(BridgeProtocol.FIELD_PERMISSION_ID, permissionId);
        ObjectNode toolNode = payload.putObject("tool");
        toolNode.put("name", tool.spec().name());
        toolNode.put("risk", riskWire(tool.risk()));
        toolNode.put("description", tool.describeAction(input));
        payload.set("input", input);
        if (workspace != null) {
            payload.put(BridgeProtocol.FIELD_WORKSPACE, workspace.root().toString());
        }
        writer.sessionEvent(
                BridgeProtocol.EV_PERMISSION_REQUESTED,
                projectId,
                sessionId,
                nextSequence.getAsLong(),
                payload
        );
    }

    private void emitResolved(String permissionId, PermissionResponse response) {
        ObjectNode payload = writer.mapper().createObjectNode();
        payload.put(BridgeProtocol.FIELD_PERMISSION_ID, permissionId);
        payload.put(BridgeProtocol.FIELD_RESPONSE, wire(response));
        writer.sessionEvent(
                BridgeProtocol.EV_PERMISSION_RESOLVED,
                projectId,
                sessionId,
                nextSequence.getAsLong(),
                payload
        );
    }

    public static String wire(PermissionResponse response) {
        return switch (response) {
            case ALLOW_ONCE -> "allow_once";
            case ALLOW_FOR_SESSION -> "allow_for_session";
            case DENY_ONCE -> "deny_once";
        };
    }

    public static PermissionResponse parseResponse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing permission response");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "allow_once" -> PermissionResponse.ALLOW_ONCE;
            case "allow_for_session", "always_allow" -> PermissionResponse.ALLOW_FOR_SESSION;
            case "deny_once", "deny" -> PermissionResponse.DENY_ONCE;
            default -> throw new IllegalArgumentException("Unknown permission response: " + value);
        };
    }

    private static String riskWire(ToolRisk risk) {
        return switch (risk) {
            case READ_ONLY -> "read_only";
            case WORKSPACE_WRITE -> "workspace_write";
            case PROCESS_EXECUTION -> "process_execution";
        };
    }
}
