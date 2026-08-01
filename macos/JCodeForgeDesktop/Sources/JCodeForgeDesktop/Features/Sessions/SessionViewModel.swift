import Foundation
import SwiftUI
import BridgeClient
import ConversationCore

enum ComposerDeliveryMode: String, CaseIterable, Identifiable {
    case steer
    case queue

    var id: String { rawValue }
}

/// Per-session view model. Subscribes to the Bridge event stream and translates
/// envelopes into a typed conversation timeline the UI renders directly. All
/// mutations happen on the MainActor (design §7.3 - MainActor ViewModel receives
/// normalized events).
@Observable
@MainActor
final class SessionViewModel {
    let bridge: BridgeClient
    let sessionId: String
    let projectId: String
    let transcriptPath: String?
    let statusModel: SessionStatusModel

    var items: [ConversationItem] = []
    var state: BridgeProtocol.SessionState {
        get { statusModel.value }
        set { statusModel.value = newValue }
    }
    var pendingPermission: PermissionRequestedPayload?
    var lastError: String?
    var usageText: String = ""
    var queuedPrompts: [QueuedPromptDescriptor] = []
    var pendingSteers: [QueuedPromptDescriptor] = []
    var queuePaused = false
    /// Completed tool outputs, derived as `toolCompleted` events arrive so the
    /// Console inspector doesn't re-scan `items` on every streaming flush.
    var toolOutputs: [ToolOutputRow] = []
    /// Advances once per presentation snapshot, not once per provider token.
    var streamRevision: UInt64 = 0

    // Composer state
    var inputText: String = ""
    var selectedModel: String
    var reasoning: String
    var thinkingVisible: Bool
    var permissionMode: String
    var models: [ModelDescriptor] = []
    var runningDeliveryMode: ComposerDeliveryMode = .steer

    private var subscription: Task<Void, Never>?
    private var subscriptionGeneration: UUID?
    @ObservationIgnored private var operations: [UUID: Task<Void, Never>] = [:]
    private var earlierItems: [ConversationItem] = []
    private let initialHistoryWindow = 80
    private let historyPageSize = 40
    private var presentedPromptIds = Set<String>()

    var isRunning: Bool { state == .running || state == .waitingApproval }
    var isWaitingApproval: Bool { state == .waitingApproval }
    var hasEarlierHistory: Bool { !earlierItems.isEmpty }
    var earlierHistoryCount: Int { earlierItems.count }
    var isSafeToEvict: Bool {
        let lifecycleIsStable = state == .idle || state == .completed || state == .cancelled
        return lifecycleIsStable
            && inputText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && pendingPermission == nil
            && pendingSteers.isEmpty
    }

    init(
        bridge: BridgeClient,
        sessionId: String,
        projectId: String,
        model: String,
        reasoning: String,
        thinkingVisible: Bool,
        permissionMode: String,
        statusModel: SessionStatusModel,
        transcriptPath: String? = nil
    ) {
        self.bridge = bridge
        self.sessionId = sessionId
        self.projectId = projectId
        self.transcriptPath = transcriptPath
        self.selectedModel = model
        self.reasoning = reasoning
        self.thinkingVisible = thinkingVisible
        self.permissionMode = permissionMode
        self.statusModel = statusModel
    }

    /// Populate the timeline from the on-disk transcript. Called once when the
    /// session is first opened; skipped if items already hold live state.
    func loadHistory() async {
        guard items.isEmpty, let path = transcriptPath else { return }
        let showThinking = thinkingVisible
        let loader = Task.detached(priority: .utility) {
            TranscriptLoader.load(transcriptPath: path, thinkingVisible: showThinking)
        }
        let history = await withTaskCancellationHandler {
            await loader.value
        } onCancel: {
            loader.cancel()
        }
        guard !Task.isCancelled, items.isEmpty else { return }
        let split = max(0, history.count - initialHistoryWindow)
        earlierItems = Array(history[..<split])
        items = Array(history[split...])
    }

    func subscribe() {
        subscription?.cancel()
        let generation = UUID()
        subscriptionGeneration = generation
        subscription = Task { [weak self] in
            guard let self else { return }
            let source = self.bridge.events(for: self.sessionId)
            let events = BridgeEventCoalescer.stream(source)
            for await env in events {
                guard self.subscriptionGeneration == generation else { break }
                self.apply(env)
                if Task.isCancelled { break }
            }
        }
    }

    func detach() {
        subscriptionGeneration = nil
        subscription?.cancel()
        subscription = nil
        operations.values.forEach { $0.cancel() }
        operations.removeAll()
    }

    /// Prepends one history page and returns the old first row as a scroll anchor.
    @discardableResult
    func loadEarlierHistory() -> UUID? {
        guard !earlierItems.isEmpty else { return nil }
        let anchor = items.first?.id
        let start = max(0, earlierItems.count - historyPageSize)
        let page = Array(earlierItems[start...])
        earlierItems.removeSubrange(start...)
        items.insert(contentsOf: page, at: 0)
        return anchor
    }

    // MARK: - Event application

    private func apply(_ env: BridgeEnvelope) {
        switch env.type {
        case BridgeProtocol.Event.sessionStateChanged:
            state = SessionStateChangedPayload(env).state
        case BridgeProtocol.Event.streamTextDelta:
            let delta = StreamTextDelta(env).delta
            if let lastIndex = items.indices.last,
               case .assistant(let document) = items[lastIndex].kind,
               document.isStreaming {
                document.append(delta)
            } else {
                finalizeStreamingItem()
                items.append(.assistant(delta, streaming: true))
            }
            streamRevision &+= 1
        case BridgeProtocol.Event.streamThinkingDelta:
            guard thinkingVisible else { return }
            let delta = StreamThinkingDelta(env).delta
            if let lastIndex = items.indices.last,
               case .thinking(let document) = items[lastIndex].kind,
               document.isStreaming {
                document.append(delta)
            } else {
                finalizeStreamingItem()
                items.append(.thinking(delta, streaming: true))
            }
            streamRevision &+= 1
        case BridgeProtocol.Event.toolStarted:
            finalizeStreamingItem()
            let payload = ToolStartedPayload(env)
            items.append(.make(.tool(ToolCallState(started: payload, completed: nil))))
        case BridgeProtocol.Event.toolCompleted:
            let payload = ToolCompletedPayload(env)
            if let idx = items.lastIndex(where: {
                if case .tool(let s) = $0.kind { return s.started.toolCallId == payload.toolCallId }
                return false
            }), case .tool(var s) = items[idx].kind {
                s.completed = payload
                items[idx].kind = .tool(s)
            }
            if !toolOutputs.contains(where: { $0.id == payload.toolCallId }) {
                toolOutputs.append(ToolOutputRow(id: payload.toolCallId, name: payload.name, output: payload.output))
            }
        case BridgeProtocol.Event.permissionRequested:
            finalizeStreamingItem()
            let payload = PermissionRequestedPayload(env)
            pendingPermission = payload
            items.append(.make(.permission(payload, resolved: nil)))
        case BridgeProtocol.Event.permissionResolved:
            let resolved = PermissionResolvedPayload(env)
            if let idx = items.lastIndex(where: {
                if case .permission(let p, _) = $0.kind { return p.permissionId == resolved.permissionId }
                return false
            }) {
                if case .permission(let p, _) = items[idx].kind {
                    items[idx].kind = .permission(p, resolved: resolved.response)
                }
            }
            if pendingPermission?.permissionId == resolved.permissionId {
                pendingPermission = nil
            }
        case BridgeProtocol.Event.assistantMessageCompleted:
            finalizeStreamingItem()
            let p = AssistantMessageCompletedPayload(env)
            usageText = "turns \(p.turns) · in \(p.inputTokens) / out \(p.outputTokens) tok"
        case BridgeProtocol.Event.usageUpdated:
            let p = UsageUpdatedPayload(env)
            usageText = "in \(p.inputTokens) / out \(p.outputTokens) tok"
        case BridgeProtocol.Event.promptQueueChanged:
            let p = PromptQueueChangedPayload(env)
            queuedPrompts = p.prompts
            queuePaused = p.paused
        case BridgeProtocol.Event.promptDequeued:
            let p = PromptDequeuedPayload(env)
            queuedPrompts.removeAll { $0.id == p.promptId }
            appendDeliveredUserPrompt(id: p.promptId, text: p.text)
        case BridgeProtocol.Event.promptSteerApplied:
            let p = PromptSteerAppliedPayload(env)
            pendingSteers.removeAll { $0.id == p.promptId }
            appendDeliveredUserPrompt(id: p.promptId, text: p.text)
        case BridgeProtocol.Event.error:
            finalizeStreamingItem()
            let err = BridgeErrorPayload(env)
            switch err.severity {
            case .info: items.append(.make(.systemNotice(err.message)))
            case .warn: items.append(.make(.systemNotice(err.message)))
            case .error:
                lastError = err.message
                items.append(.make(.errorNotice(err.message)))
            }
        default:
            break
        }
    }

    /// Commits the mutable Markdown tail at content-block boundaries.
    private func finalizeStreamingItem() {
        guard let lastIndex = items.indices.last else { return }
        switch items[lastIndex].kind {
        case .assistant(let document) where document.isStreaming:
            document.finalize()
            streamRevision &+= 1
        case .thinking(let document) where document.isStreaming:
            document.finalize()
            streamRevision &+= 1
        default:
            break
        }
    }

    // MARK: - Actions

    func send() {
        let text = inputText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return }
        if executeLocalCommand(text) {
            inputText = ""
            return
        }
        // A failed/interrupted turn leaves the last message as user input; submitting
        // again would hit "previous turn is still pending". Force Retry/Clear instead.
        guard state != .needsAttention else { return }
        inputText = ""
        if isRunning {
            deliverDuringRun(text, mode: runningDeliveryMode)
            return
        }
        items.append(.make(.user(text)))
        performOperation { viewModel in
            do {
                try await viewModel.bridge.submitPrompt(viewModel.sessionId, text: text)
            } catch {
                guard !Task.isCancelled else { return }
                viewModel.presentSendFailure(error, restoring: text)
            }
        }
    }

    func applyInitialQueue(_ prompts: [QueuedPromptDescriptor], paused: Bool) {
        queuedPrompts = prompts
        queuePaused = paused
    }

    func enqueue(_ text: String) {
        let normalized = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty else { return }
        performOperation { viewModel in
            do {
                _ = try await viewModel.bridge.enqueuePrompt(
                    viewModel.sessionId,
                    text: normalized
                )
            } catch {
                guard !Task.isCancelled else { return }
                viewModel.presentSendFailure(error, restoring: normalized)
            }
        }
    }

    func updateQueuedPrompt(id: String, text: String) {
        let normalized = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !normalized.isEmpty else { return }
        performOperation { viewModel in
            do {
                try await viewModel.bridge.updateQueuedPrompt(
                    viewModel.sessionId,
                    promptId: id,
                    text: normalized
                )
            } catch {
                guard !Task.isCancelled else { return }
                viewModel.presentSendFailure(error)
            }
        }
    }

    func removeQueuedPrompt(id: String) {
        performOperation { viewModel in
            do {
                try await viewModel.bridge.removeQueuedPrompt(
                    viewModel.sessionId,
                    promptId: id
                )
            } catch {
                guard !Task.isCancelled else { return }
                viewModel.presentSendFailure(error)
            }
        }
    }

    func moveQueuedPrompt(id: String, to index: Int) {
        performOperation { viewModel in
            do {
                try await viewModel.bridge.moveQueuedPrompt(
                    viewModel.sessionId,
                    promptId: id,
                    to: index
                )
            } catch {
                guard !Task.isCancelled else { return }
                viewModel.presentSendFailure(error)
            }
        }
    }

    func resumeQueue() {
        performOperation { viewModel in
            do {
                try await viewModel.bridge.resumePromptQueue(viewModel.sessionId)
            } catch {
                guard !Task.isCancelled else { return }
                viewModel.presentSendFailure(error)
            }
        }
    }

    func respond(permissionId: String, _ response: BridgeProtocol.PermissionResponse) {
        performOperation { viewModel in
            try? await viewModel.bridge.respondPermission(
                viewModel.sessionId,
                permissionId: permissionId,
                response
            )
        }
    }

    func stop() {
        performOperation { viewModel in
            try? await viewModel.bridge.cancelSession(viewModel.sessionId)
        }
    }

    func retry() {
        performOperation { viewModel in
            try? await viewModel.bridge.retrySession(viewModel.sessionId)
        }
    }

    func clear() {
        performOperation { viewModel in
            do {
                try await viewModel.bridge.clearSession(viewModel.sessionId)
            } catch {
                guard !Task.isCancelled else { return }
                viewModel.presentSendFailure(error)
                return
            }
            guard !Task.isCancelled else { return }
            viewModel.items.removeAll()
            viewModel.earlierItems.removeAll()
            viewModel.lastError = nil
            viewModel.usageText = ""
            viewModel.queuedPrompts.removeAll()
            viewModel.pendingSteers.removeAll()
            viewModel.queuePaused = false
            viewModel.presentedPromptIds.removeAll()
            viewModel.toolOutputs.removeAll()
        }
    }

    /// Quotes a selected message region into the composer for a reply.
    func quoteReply(_ selection: String) {
        let trimmed = selection.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        let quoted = trimmed
            .components(separatedBy: .newlines)
            .map { "> \($0)" }
            .joined(separator: "\n")
        if inputText.isEmpty {
            inputText = quoted + "\n\n"
        } else {
            inputText = inputText.trimmingCharacters(in: .whitespacesAndNewlines) + "\n\n" + quoted + "\n\n"
        }
    }

    func changeModel(_ model: String) {        selectedModel = model
        performOperation { viewModel in
            try? await viewModel.bridge.selectModel(viewModel.sessionId, model)
        }
    }

    func changeReasoning(_ effort: String) {
        reasoning = effort
        performOperation { viewModel in
            try? await viewModel.bridge.setReasoning(viewModel.sessionId, effort)
        }
    }

    func changeThinking(_ visible: Bool) {
        thinkingVisible = visible
        performOperation { viewModel in
            try? await viewModel.bridge.setThinking(viewModel.sessionId, visible: visible)
        }
    }

    func changePermissionMode(_ mode: String) {
        let previous = permissionMode
        permissionMode = mode
        performOperation { viewModel in
            do {
                try await viewModel.bridge.setPermissionMode(viewModel.sessionId, mode)
            } catch {
                guard !Task.isCancelled else { return }
                viewModel.permissionMode = previous
                viewModel.presentSendFailure(error)
            }
        }
    }

    private func deliverDuringRun(_ text: String, mode: ComposerDeliveryMode) {
        performOperation { viewModel in
            do {
                switch mode {
                case .steer:
                    let delivery = try await viewModel.bridge.steerPrompt(
                        viewModel.sessionId,
                        text: text
                    )
                    if delivery.delivery == .steer,
                       !viewModel.presentedPromptIds.contains(delivery.promptId),
                       !viewModel.pendingSteers.contains(where: { $0.id == delivery.promptId }) {
                        viewModel.pendingSteers.append(.init(id: delivery.promptId, text: text))
                    }
                case .queue:
                    _ = try await viewModel.bridge.enqueuePrompt(
                        viewModel.sessionId,
                        text: text
                    )
                }
            } catch {
                guard !Task.isCancelled else { return }
                viewModel.presentSendFailure(error, restoring: text)
            }
        }
    }

    /// Own every one-shot Bridge request so switching/deleting a session can
    /// cancel it. This prevents an old view model from applying a late response
    /// after it has been detached from navigation state.
    private func performOperation(
        _ operation: @escaping @MainActor @Sendable (SessionViewModel) async -> Void
    ) {
        let id = UUID()
        let task = Task { [weak self] in
            guard let self else { return }
            await operation(self)
            self.operations.removeValue(forKey: id)
        }
        operations[id] = task
    }

    private func appendDeliveredUserPrompt(id: String, text: String) {
        guard presentedPromptIds.insert(id).inserted else { return }
        finalizeStreamingItem()
        items.append(.make(.user(text)))
    }

    private func executeLocalCommand(_ text: String) -> Bool {
        let parts = text.split(maxSplits: 1, whereSeparator: \Character.isWhitespace)
        guard let command = parts.first.map(String.init), command.hasPrefix("/") else {
            return false
        }
        let argument = parts.count > 1 ? String(parts[1]) : ""
        switch command.lowercased() {
        case "/clear" where argument.isEmpty && !isRunning:
            clear()
            return true
        case "/retry" where argument.isEmpty && !isRunning:
            retry()
            return true
        case "/stop" where argument.isEmpty && isRunning:
            stop()
            return true
        case "/queue" where !argument.isEmpty:
            enqueue(argument)
            return true
        case "/steer" where !argument.isEmpty:
            deliverDuringRun(argument, mode: .steer)
            return true
        case "/help" where argument.isEmpty:
            items.append(.make(.systemNotice(
                "/queue <message> · /steer <message> · /stop · /retry · /clear"
            )))
            return true
        default:
            return false
        }
    }

    private func presentSendFailure(_ error: Error, restoring text: String? = nil) {
        lastError = error.localizedDescription
        items.append(.make(.errorNotice(error.localizedDescription)))
        if let text, inputText.isEmpty {
            inputText = text
        }
    }
}
