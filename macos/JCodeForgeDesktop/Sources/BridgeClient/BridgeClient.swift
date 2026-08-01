import Foundation

/// Credentials and defaults sent to the Java host in the `initialize` message.
/// API keys travel here over stdin and are never placed in argv or the environment.
public struct BridgeInitializeConfig: Sendable {
    public var provider: String
    public var apiKey: String
    public var model: String
    public var baseUrl: String?
    public var authMode: String?
    public var apiVersion: String?
    public var reasoningEffort: String
    public var thinkingVisible: Bool
    public var permissionMode: String
    public var maxTurns: Int
    public var maxTokens: Int

    public init(
        provider: String,
        apiKey: String,
        model: String,
        baseUrl: String? = nil,
        authMode: String? = nil,
        apiVersion: String? = nil,
        reasoningEffort: String = "auto",
        thinkingVisible: Bool = false,
        permissionMode: String = "default",
        maxTurns: Int = 30,
        maxTokens: Int = 8192
    ) {
        self.provider = provider
        self.apiKey = apiKey
        self.model = model
        self.baseUrl = baseUrl
        self.authMode = authMode
        self.apiVersion = apiVersion
        self.reasoningEffort = reasoningEffort
        self.thinkingVisible = thinkingVisible
        self.permissionMode = permissionMode
        self.maxTurns = maxTurns
        self.maxTokens = maxTokens
    }

    public var payload: [String: Any] {
        var p: [String: Any] = [
            "provider": provider,
            "apiKey": apiKey,
            "model": model,
            "reasoningEffort": reasoningEffort,
            "thinkingVisible": thinkingVisible,
            "permissionMode": permissionMode,
            "maxTurns": maxTurns,
            "maxTokens": maxTokens,
        ]
        if let baseUrl { p["baseUrl"] = baseUrl }
        if let authMode { p["authMode"] = authMode }
        if let apiVersion { p["apiVersion"] = apiVersion }
        return p
    }
}

/// High-level, typed façade over `BridgeRuntime`. Each method maps to one Bridge
/// request and decodes the `result` payload into a Swift struct.
public final class BridgeClient: @unchecked Sendable {
    public let runtime: BridgeRuntime

    public init(runtime: BridgeRuntime = BridgeRuntime()) {
        self.runtime = runtime
    }

    public func initialize(_ config: BridgeInitializeConfig) async throws -> InitializeResult {
        let env = try await runtime.sendRequest(
            BridgeProtocol.Request.initialize,
            payload: config.payload
        )
        return InitializeResult(env)
    }

    public func openProject(projectId: String, workspace: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.projectOpen,
            payload: ["projectId": projectId, "workspace": workspace]
        )
    }

    public func closeProject(projectId: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.projectClose,
            payload: ["projectId": projectId]
        )
    }

    public func createSession(projectId: String) async throws -> CreateSessionResult {
        let env = try await runtime.sendRequest(
            BridgeProtocol.Request.sessionCreate,
            payload: ["projectId": projectId]
        )
        return CreateSessionResult(env)
    }

    public func listSessions(projectId: String) async throws -> [SessionSummaryDescriptor] {
        let env = try await runtime.sendRequest(
            BridgeProtocol.Request.sessionList,
            payload: ["projectId": projectId]
        )
        return ((env.payload["sessions"] as? [Any]) ?? [])
            .map(SessionSummaryDescriptor.init)
    }

    public func listWorkspaceFiles(projectId: String, limit: Int = 6_000) async throws -> [String] {
        let env = try await runtime.sendRequest(
            BridgeProtocol.Request.projectFilesList,
            payload: ["projectId": projectId, "limit": limit]
        )
        return (env.payload["files"] as? [String]) ?? []
    }

    public func resumeSession(projectId: String, sessionId: String?) async throws -> CreateSessionResult {
        var payload: [String: Any] = ["projectId": projectId]
        if let sessionId { payload["sessionId"] = sessionId }
        let env = try await runtime.sendRequest(
            BridgeProtocol.Request.sessionResume,
            payload: payload
        )
        return CreateSessionResult(env)
    }

    /// Releases the host-side session executor and transcript lock without
    /// deleting persisted history. Used when evicting an inactive UI cache.
    public func closeSession(_ sessionId: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.sessionClose,
            payload: [:], sessionId: sessionId
        )
    }

    /// Closes the host-side session before deleting its locked JSONL transcript.
    /// The Java host owns this operation so lifecycle and file deletion are one
    /// ordered transaction instead of racing a GUI-side `FileManager` unlink.
    public func deleteSession(projectId: String, sessionId: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.sessionDelete,
            payload: ["projectId": projectId],
            sessionId: sessionId,
            projectId: projectId
        )
    }

    public func cancelSession(_ sessionId: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.sessionCancel,
            payload: [:], sessionId: sessionId
        )
    }

    /// Re-runs a failed or interrupted turn without re-appending the user input.
    public func retrySession(_ sessionId: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.sessionRetry,
            payload: [:], sessionId: sessionId
        )
    }

    /// Discards the conversation history for a session.
    public func clearSession(_ sessionId: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.sessionClear,
            payload: [:], sessionId: sessionId
        )
    }

    /// Returns once the host has accepted the prompt; streaming events arrive on
    /// `events(for:)` and the turn completes with `assistant.message.completed`.
    public func submitPrompt(_ sessionId: String, text: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.promptSubmit,
            payload: ["text": text], sessionId: sessionId
        )
    }

    /// Adds a correction to the currently running agent loop. A terminal race
    /// is reported as `.queue`, so callers never lose the user's text.
    public func steerPrompt(_ sessionId: String, text: String) async throws -> PromptDeliveryResult {
        let env = try await runtime.sendRequest(
            BridgeProtocol.Request.promptSteer,
            payload: ["text": text], sessionId: sessionId
        )
        return PromptDeliveryResult(env)
    }

    public func enqueuePrompt(_ sessionId: String, text: String) async throws -> PromptDeliveryResult {
        let env = try await runtime.sendRequest(
            BridgeProtocol.Request.promptEnqueue,
            payload: ["text": text], sessionId: sessionId
        )
        return PromptDeliveryResult(env)
    }

    public func updateQueuedPrompt(_ sessionId: String, promptId: String, text: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.promptQueueUpdate,
            payload: ["promptId": promptId, "text": text], sessionId: sessionId
        )
    }

    public func removeQueuedPrompt(_ sessionId: String, promptId: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.promptQueueRemove,
            payload: ["promptId": promptId], sessionId: sessionId
        )
    }

    public func moveQueuedPrompt(_ sessionId: String, promptId: String, to index: Int) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.promptQueueMove,
            payload: ["promptId": promptId, "index": index], sessionId: sessionId
        )
    }

    public func resumePromptQueue(_ sessionId: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.promptQueueResume,
            payload: [:], sessionId: sessionId
        )
    }

    public func respondPermission(
        _ sessionId: String,
        permissionId: String,
        _ response: BridgeProtocol.PermissionResponse
    ) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.permissionRespond,
            payload: ["permissionId": permissionId, "response": response.rawValue],
            sessionId: sessionId
        )
    }

    public func listModels() async throws -> [ModelDescriptor] {
        let env = try await runtime.sendRequest(BridgeProtocol.Request.modelList)
        let arr = (env.payload["models"] as? [Any]) ?? []
        return arr.map(ModelDescriptor.init)
    }

    public func selectModel(_ sessionId: String, _ model: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.modelSelect,
            payload: ["model": model], sessionId: sessionId
        )
    }

    public func setReasoning(_ sessionId: String, _ effort: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.reasoningSet,
            payload: ["reasoningEffort": effort], sessionId: sessionId
        )
    }

    public func setThinking(_ sessionId: String, visible: Bool) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.thinkingSet,
            payload: ["thinkingVisible": visible], sessionId: sessionId
        )
    }

    public func setPermissionMode(_ sessionId: String, _ mode: String) async throws {
        _ = try await runtime.sendRequest(
            BridgeProtocol.Request.permissionModeSet,
            payload: ["permissionMode": mode], sessionId: sessionId
        )
    }

    public func diffSnapshot(projectId: String?) async throws -> DiffSnapshot {
        var payload: [String: Any] = [:]
        if let projectId { payload["projectId"] = projectId }
        let env = try await runtime.sendRequest(BridgeProtocol.Request.diffSnapshot, payload: payload)
        return DiffSnapshot(env)
    }

    public func diagnoseRuntime(projectId: String? = nil) async throws -> RuntimeSnapshot {
        var payload: [String: Any] = [:]
        if let projectId { payload["projectId"] = projectId }
        let env = try await runtime.sendRequest(BridgeProtocol.Request.runtimeDiagnose, payload: payload)
        return RuntimeSnapshot(BridgePayload(env.payload["runtime"] as? [String: Any] ?? [:]))
    }

    public func events(for sessionId: String) -> AsyncStream<BridgeEnvelope> {
        runtime.events(for: sessionId)
    }
}
