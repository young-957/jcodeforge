import Foundation

/// Wire protocol type names, mirroring `dev.jcodeforge.bridge.BridgeProtocol`
/// on the Java side. Kept in sync so encode/decode round-trips exactly.
public enum BridgeProtocol {
    public static let version = "1"

    // Requests (Swift -> Java)
    public enum Request {
        public static let initialize = "initialize"
        public static let projectOpen = "project.open"
        public static let projectClose = "project.close"
        public static let sessionCreate = "session.create"
        public static let sessionList = "session.list"
        public static let sessionResume = "session.resume"
        public static let sessionClose = "session.close"
        public static let sessionDelete = "session.delete"
        public static let sessionCancel = "session.cancel"
        public static let sessionRetry = "session.retry"
        public static let sessionClear = "session.clear"
        public static let promptSubmit = "prompt.submit"
        public static let promptSteer = "prompt.steer"
        public static let promptEnqueue = "prompt.enqueue"
        public static let promptQueueUpdate = "prompt.queue.update"
        public static let promptQueueRemove = "prompt.queue.remove"
        public static let promptQueueMove = "prompt.queue.move"
        public static let promptQueueResume = "prompt.queue.resume"
        public static let permissionRespond = "permission.respond"
        public static let modelList = "model.list"
        public static let modelSelect = "model.select"
        public static let reasoningSet = "reasoning.set"
        public static let thinkingSet = "thinking.set"
        public static let permissionModeSet = "permission.mode.set"
        public static let diffSnapshot = "diff.snapshot"
        public static let runtimeDiagnose = "runtime.diagnose"
        public static let projectFilesList = "project.files.list"
    }

    // Events (Java -> Swift)
    public enum Event {
        public static let result = "result"
        public static let error = "error"
        public static let initialized = "initialized"
        public static let sessionStateChanged = "session.state.changed"
        public static let streamTextDelta = "stream.text.delta"
        public static let streamThinkingDelta = "stream.thinking.delta"
        public static let assistantMessageCompleted = "assistant.message.completed"
        public static let toolStarted = "tool.started"
        public static let toolOutput = "tool.output"
        public static let toolCompleted = "tool.completed"
        public static let permissionRequested = "permission.requested"
        public static let permissionResolved = "permission.resolved"
        public static let fileChanged = "file.changed"
        public static let diffChanged = "diff.changed"
        public static let usageUpdated = "usage.updated"
        public static let promptSteerApplied = "prompt.steer.applied"
        public static let promptQueueChanged = "prompt.queue.changed"
        public static let promptDequeued = "prompt.dequeued"
    }

    public enum SessionState: String, Sendable {
        case idle
        case running
        case waitingApproval = "waiting_approval"
        case needsAttention = "needs_attention"
        case completed
        case cancelled
    }

    public enum PermissionResponse: String, Sendable {
        case allowOnce = "allow_once"
        case allowForSession = "allow_for_session"
        case denyOnce = "deny_once"
    }

    public enum ToolRisk: String, Sendable {
        case readOnly = "read_only"
        case workspaceWrite = "workspace_write"
        case processExecution = "process_execution"
    }
}
