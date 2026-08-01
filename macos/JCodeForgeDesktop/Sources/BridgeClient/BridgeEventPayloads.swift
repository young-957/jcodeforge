import Foundation

/// Typed views over event and result payloads. The wire envelope stays
/// loosely typed; these structs give the UI safe accessors and centralize the
/// field names so they can be reviewed against the Java side in one place.

public struct StreamTextDelta {
    public let delta: String
    public init(_ envelope: BridgeEnvelope) {
        self.delta = BridgePayload(envelope.payload).string("delta") ?? ""
    }
}

public struct StreamThinkingDelta {
    public let delta: String
    public init(_ envelope: BridgeEnvelope) {
        self.delta = BridgePayload(envelope.payload).string("delta") ?? ""
    }
}

public struct ToolStartedPayload {
    public let toolCallId: String
    public let name: String
    public let input: [String: Any]
    public let description: String
    public let workingDirectory: String?
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.toolCallId = p.string("toolCallId") ?? ""
        self.name = p.string("name") ?? ""
        self.input = p.dict("input") ?? [:]
        self.description = p.string("description") ?? name
        self.workingDirectory = p.string("workingDirectory")
    }
    public init(toolCallId: String, name: String, input: [String: Any], description: String, workingDirectory: String? = nil) {
        self.toolCallId = toolCallId
        self.name = name
        self.input = input
        self.description = description
        self.workingDirectory = workingDirectory
    }
}

public struct ToolCompletedPayload {
    public let toolCallId: String
    public let name: String
    public let success: Bool
    public let durationMs: Int
    public let output: String
    public let truncated: Bool
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.toolCallId = p.string("toolCallId") ?? ""
        self.name = p.string("name") ?? ""
        self.success = p.bool("success")
        self.durationMs = p.int("durationMs")
        self.output = p.string("output") ?? ""
        self.truncated = p.bool("truncated")
    }
    public init(toolCallId: String, name: String, success: Bool, durationMs: Int = 0, output: String, truncated: Bool = false) {
        self.toolCallId = toolCallId
        self.name = name
        self.success = success
        self.durationMs = durationMs
        self.output = output
        self.truncated = truncated
    }
}

public struct PermissionRequestedPayload {
    public let permissionId: String
    public let toolName: String
    public let risk: BridgeProtocol.ToolRisk
    public let description: String
    public let input: [String: Any]
    public let workingDirectory: String?
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.permissionId = p.string("permissionId") ?? ""
        let tool = BridgePayload(p.dict("tool") ?? [:])
        self.toolName = tool.string("name") ?? ""
        self.risk = BridgeProtocol.ToolRisk(rawValue: tool.string("risk") ?? "") ?? .processExecution
        self.description = tool.string("description") ?? toolName
        self.input = p.dict("input") ?? [:]
        self.workingDirectory = p.string("workingDirectory")
    }
}

public struct PermissionResolvedPayload {
    public let permissionId: String
    public let response: BridgeProtocol.PermissionResponse
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.permissionId = p.string("permissionId") ?? ""
        self.response = BridgeProtocol.PermissionResponse(rawValue: p.string("response") ?? "") ?? .denyOnce
    }
}

public struct SessionStateChangedPayload {
    public let state: BridgeProtocol.SessionState
    public init(_ envelope: BridgeEnvelope) {
        let raw = BridgePayload(envelope.payload).string("state") ?? "idle"
        self.state = BridgeProtocol.SessionState(rawValue: raw) ?? .idle
    }
}

public struct AssistantMessageCompletedPayload {
    public let stopReason: String
    public let turns: Int
    public let inputTokens: Int
    public let outputTokens: Int
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.stopReason = p.string("stopReason") ?? "unknown"
        self.turns = p.int("turns")
        let usage = BridgePayload(p.dict("usage") ?? [:])
        self.inputTokens = usage.int("inputTokens")
        self.outputTokens = usage.int("outputTokens")
    }
}

public struct UsageUpdatedPayload {
    public let inputTokens: Int
    public let outputTokens: Int
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.inputTokens = p.int("inputTokens")
        self.outputTokens = p.int("outputTokens")
    }
}

public struct QueuedPromptDescriptor: Identifiable, Equatable, Sendable {
    public let id: String
    public let text: String
    public let createdAt: String

    public init(id: String, text: String, createdAt: String = "") {
        self.id = id
        self.text = text
        self.createdAt = createdAt
    }

    public init(_ any: Any) {
        let p = BridgePayload(any as? [String: Any] ?? [:])
        self.id = p.string("promptId") ?? ""
        self.text = p.string("text") ?? ""
        self.createdAt = p.string("createdAt") ?? ""
    }
}

public struct PromptQueueChangedPayload {
    public let prompts: [QueuedPromptDescriptor]
    public let paused: Bool

    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.prompts = (p.array("prompts") ?? []).map(QueuedPromptDescriptor.init)
        self.paused = p.bool("paused")
    }
}

public struct PromptDequeuedPayload {
    public let promptId: String
    public let text: String

    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.promptId = p.string("promptId") ?? ""
        self.text = p.string("text") ?? ""
    }
}

public struct PromptSteerAppliedPayload {
    public let promptId: String
    public let text: String

    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.promptId = p.string("promptId") ?? ""
        self.text = p.string("text") ?? ""
    }
}

public struct BridgeErrorPayload {
    public enum Severity: String { case info, warn, error }
    public let severity: Severity
    public let code: String
    public let message: String
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.severity = Severity(rawValue: p.string("severity") ?? "error") ?? .error
        self.code = p.string("code") ?? "error"
        self.message = p.string("message") ?? "Unknown error"
    }
}

// MARK: - Result payloads

public struct InitializeResult {
    public let protocolVersion: String
    public let provider: String
    public let model: String
    public let capabilities: [String]
    public let runtime: RuntimeSnapshot
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.protocolVersion = p.string("protocolVersion") ?? BridgeProtocol.version
        self.provider = p.string("provider") ?? ""
        self.model = p.string("model") ?? ""
        self.capabilities = (p.array("capabilities") as? [String]) ?? []
        self.runtime = RuntimeSnapshot(BridgePayload(p.dict("runtime") ?? [:]))
    }
}

public struct CreateSessionResult {
    public let sessionId: String
    public let projectId: String
    public let provider: String
    public let model: String
    public let messageCount: Int
    public let resumed: Bool
    public let queuedPrompts: [QueuedPromptDescriptor]
    public let queuePaused: Bool
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.sessionId = p.string("sessionId") ?? ""
        self.projectId = p.string("projectId") ?? ""
        self.provider = p.string("provider") ?? ""
        self.model = p.string("model") ?? ""
        self.messageCount = p.int("messageCount")
        self.resumed = p.bool("resumed")
        self.queuedPrompts = (p.array("queuedPrompts") ?? []).map(QueuedPromptDescriptor.init)
        self.queuePaused = p.bool("queuePaused")
    }
}

public struct SessionSummaryDescriptor: Identifiable, Equatable, Sendable {
    public let id: String
    public let transcriptPath: String
    public let updatedAt: String
    public let title: String

    public init(_ any: Any) {
        let p = BridgePayload(any as? [String: Any] ?? [:])
        self.id = p.string("sessionId") ?? ""
        self.transcriptPath = p.string("transcriptPath") ?? ""
        self.updatedAt = p.string("updatedAt") ?? ""
        self.title = p.string("title") ?? ""
    }
}

public struct PromptDeliveryResult: Equatable, Sendable {
    public enum Delivery: String, Sendable {
        case steer
        case queue
    }

    public let promptId: String
    public let delivery: Delivery
    public let position: Int?

    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.promptId = p.string("promptId") ?? ""
        self.delivery = Delivery(rawValue: p.string("delivery") ?? "queue") ?? .queue
        self.position = p.raw["position"] == nil ? nil : p.int("position")
    }
}

public struct ModelDescriptor: Identifiable, Equatable {
    public let id: String
    public let displayName: String
    public let contextWindow: Int
    public let createdAt: Int
    public init(id: String, displayName: String, contextWindow: Int, createdAt: Int) {
        self.id = id
        self.displayName = displayName
        self.contextWindow = contextWindow
        self.createdAt = createdAt
    }
    public init(_ any: Any) {
        let d = BridgePayload(any as? [String: Any] ?? [:])
        self.id = d.string("id") ?? ""
        self.displayName = d.string("displayName") ?? d.string("id") ?? ""
        self.contextWindow = d.int("contextWindow")
        self.createdAt = d.int("createdAt")
    }
}

public struct RuntimeSnapshot {
    public struct Tool {
        public let available: Bool
        public let version: String
        public let error: String?
    }
    public let java: Tool
    public let git: Tool
    public let ripgrep: Tool
    public init(_ p: BridgePayload) {
        self.java = RuntimeSnapshot.tool(p.dict("java"))
        self.git = RuntimeSnapshot.tool(p.dict("git"))
        self.ripgrep = RuntimeSnapshot.tool(p.dict("ripgrep"))
    }
    private static func tool(_ d: [String: Any]?) -> Tool {
        let p = BridgePayload(d ?? [:])
        return Tool(
            available: p.bool("available"),
            version: p.string("version") ?? "",
            error: p.string("error")
        )
    }
}

public struct DiffFile: Identifiable, Equatable {
    public let path: String
    public let status: String
    public let oldPath: String?
    public var id: String { path }
    public init(_ any: Any) {
        let p = BridgePayload(any as? [String: Any] ?? [:])
        self.path = p.string("path") ?? ""
        self.status = p.string("status") ?? "modified"
        self.oldPath = p.string("oldPath")
    }
}

public struct DiffSnapshot {
    public let files: [DiffFile]
    public let unifiedDiff: String
    public let totalAdded: Int
    public let totalDeleted: Int
    public let isRepository: Bool
    public let error: String?
    public init(_ envelope: BridgeEnvelope) {
        let p = BridgePayload(envelope.payload)
        self.files = (p.array("files") ?? []).map(DiffFile.init)
        self.unifiedDiff = p.string("unifiedDiff") ?? ""
        self.totalAdded = p.int("totalAdded")
        self.totalDeleted = p.int("totalDeleted")
        self.isRepository = p.bool("isRepository")
        self.error = p.string("error")
    }
}
