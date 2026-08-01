import AppKit
import SwiftUI
import BridgeClient
import ConversationCore

/// Composer 2.0: editable prompt queue, mid-turn steer/queue delivery, slash
/// command discovery, and workspace-scoped file references.
struct Composer: View {
    @Environment(AppState.self) private var state
    @Bindable var vm: SessionViewModel
    @FocusState private var focused: Bool
    @State private var referenceError: String?
    @State private var fileSearchIndex = WorkspaceFileSearchIndex()
    @State private var mentionSuggestions: [ComposerSuggestion] = []

    private var workspacePath: String? { state.selectedProject?.workspacePath }
    private var projectId: String? { state.selectedProject?.id }
    private var workspaceFiles: [String] {
        projectId.flatMap { state.workspaceFilesByProject[$0] } ?? []
    }
    private var workspaceIndexError: String? {
        projectId.flatMap { state.workspaceFileIndexErrors[$0] }
    }
    private var workspaceIndexRevision: UInt64 {
        projectId.flatMap { state.workspaceFileIndexRevisions[$0] } ?? 0
    }

    var body: some View {
        let visibleSuggestions = suggestions
        let mentionQuery = ComposerInputParser.trailingMentionQuery(in: vm.inputText)
        VStack(spacing: 0) {
            Divider()
            VStack(alignment: .leading, spacing: 8) {
                if !vm.pendingSteers.isEmpty {
                    PendingSteersPanel(prompts: vm.pendingSteers)
                }

                if !vm.queuedPrompts.isEmpty {
                    PromptQueuePanel(vm: vm)
                }

                if !visibleSuggestions.isEmpty {
                    ComposerSuggestions(
                        suggestions: visibleSuggestions,
                        onSelect: applySuggestion
                    )
                }

                TextEditor(text: $vm.inputText)
                    .font(.system(size: 14))
                    .scrollContentBackground(.hidden)
                    .frame(minHeight: 42, maxHeight: 180)
                    .focused($focused)
                    .onKeyPress(.return, phases: .down) { press in
                        if press.modifiers.contains(.shift) { return .ignored }
                        // 中文/日文输入法有未确认的候选词（marked text）时，
                        // 回车是"确认当前候选词"按键，必须交给输入法处理，
                        // 否则拼音会直接变成发送的内容。
                        if Self.hasMarkedText {
                            return .ignored
                        }
                        if let first = suggestions.first {
                            applySuggestion(first)
                        } else {
                            vm.send()
                        }
                        return .handled
                    }
                    .dropDestination(for: URL.self) { urls, _ in
                        addFileReferences(urls)
                    }
                    .padding(4)
                    .background(.quaternary.opacity(0.4), in: RoundedRectangle(cornerRadius: 9))

                if let referenceError {
                    Label(referenceError, systemImage: "exclamationmark.triangle")
                        .font(.caption2)
                        .foregroundStyle(.orange)
                } else if let workspaceIndexError {
                    HStack(spacing: 6) {
                        Label(state.tr("Workspace index unavailable"), systemImage: "exclamationmark.triangle")
                            .help(workspaceIndexError)
                        Spacer()
                        Button(state.tr("Retry")) {
                            guard let projectId else { return }
                            state.requestProjectIndexRefresh(projectId)
                        }
                        .buttonStyle(.borderless)
                    }
                    .font(.caption2)
                    .foregroundStyle(.orange)
                }

                HStack(spacing: 10) {
                    Button(action: chooseFiles) {
                        Image(systemName: "paperclip")
                    }
                    .buttonStyle(.borderless)
                    .help(state.tr("Reference workspace files"))
                    .disabled(workspacePath == nil)

                    if vm.isRunning {
                        Picker(state.tr("Delivery"), selection: $vm.runningDeliveryMode) {
                            Label(state.tr("Steer"), systemImage: "arrow.triangle.turn.up.right.diamond")
                                .tag(ComposerDeliveryMode.steer)
                            Label(state.tr("Queue"), systemImage: "text.line.first.and.arrowtriangle.forward")
                                .tag(ComposerDeliveryMode.queue)
                        }
                        .pickerStyle(.segmented)
                        .fixedSize()
                        .help(state.tr("Steer changes the current run; Queue starts after it."))
                    }

                    HStack(spacing: 5) {
                        Image(systemName: "slider.horizontal.3").foregroundStyle(.secondary)
                        Picker(state.tr("Reasoning"), selection: reasoningBinding) {
                            ForEach(["auto", "low", "medium", "high"], id: \.self) {
                                Text($0.capitalized).tag($0)
                            }
                        }
                        .labelsHidden()
                        .pickerStyle(.menu)
                    }

                    Toggle(isOn: thinkingBinding) {
                        Label(state.tr("Thinking"), systemImage: "brain").font(.caption)
                    }
                    .toggleStyle(.checkbox)

                    Spacer(minLength: 8)

                    if vm.state == .needsAttention {
                        Button { vm.retry() } label: {
                            Label(state.tr("Retry"), systemImage: "arrow.clockwise")
                        }
                        .buttonStyle(.borderedProminent)
                        Button(role: .destructive) { vm.clear() } label: {
                            Label(state.tr("Clear"), systemImage: "trash")
                        }
                    } else {
                        if vm.isRunning {
                            Button(role: .destructive) { vm.stop() } label: {
                                Image(systemName: "stop.fill")
                            }
                            .help(state.tr("Stop"))
                        }
                        Button { vm.send() } label: {
                            Label(sendTitle, systemImage: sendSymbol)
                        }
                        .keyboardShortcut(.return, modifiers: .command)
                        .buttonStyle(.borderedProminent)
                        .disabled(vm.inputText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                    }
                }
            }
            .padding(12)
            .background(.regularMaterial)
        }
        .task(id: WorkspaceIndexTaskID(projectId: projectId, revision: workspaceIndexRevision)) {
            let paths = workspaceFiles
            let index = await Task.detached(priority: .utility) {
                WorkspaceFileSearchIndex(paths: paths)
            }.value
            guard !Task.isCancelled else { return }
            fileSearchIndex = index
        }
        .task(id: SuggestionTaskID(query: mentionQuery, revision: workspaceIndexRevision)) {
            guard let query = mentionQuery else {
                mentionSuggestions = []
                return
            }
            do {
                try await Task.sleep(for: .milliseconds(35))
            } catch {
                return
            }
            let index = fileSearchIndex
            let matches = await Task.detached(priority: .userInitiated) {
                index.matches(query: query)
            }.value
            guard !Task.isCancelled else { return }
            mentionSuggestions = matches.map {
                ComposerSuggestion(kind: .file, title: $0, detail: state.tr("Workspace file"))
            }
        }
        .onChange(of: state.focusRequestID) { _, _ in
            if state.focusTarget == .conversation { focused = true }
        }
    }

    private var sendTitle: String {
        guard vm.isRunning else { return state.tr("Send") }
        return state.tr(vm.runningDeliveryMode == .steer ? "Steer" : "Queue")
    }

    private var sendSymbol: String {
        guard vm.isRunning else { return "paperplane.fill" }
        return vm.runningDeliveryMode == .steer
            ? "arrow.triangle.turn.up.right.diamond.fill"
            : "text.line.first.and.arrowtriangle.forward"
    }

    private var suggestions: [ComposerSuggestion] {
        if ComposerInputParser.trailingMentionQuery(in: vm.inputText) != nil {
            return mentionSuggestions
        }
        if let query = ComposerInputParser.slashCommandQuery(in: vm.inputText) {
            return Self.commands
                .filter { query.isEmpty || $0.title.dropFirst().lowercased().contains(query) }
        }
        return []
    }

    private func applySuggestion(_ suggestion: ComposerSuggestion) {
        switch suggestion.kind {
        case .file:
            vm.inputText = ComposerInputParser.replacingTrailingMention(
                in: vm.inputText,
                with: suggestion.title
            )
        case .command:
            vm.inputText = suggestion.title + (suggestion.acceptsArgument ? " " : "")
        }
        focused = true
    }

    /// True while an IME (Chinese/Japanese pinyin, Kana, etc.) has uncommitted
    /// marked text in the focused editor. The Return key during marked text
    /// commits the composition; it must not trigger send.
    private static var hasMarkedText: Bool {
        guard let editor = NSApp.keyWindow?.firstResponder as? NSTextView else {
            return false
        }
        let range = editor.markedRange()
        return range.location != NSNotFound && range.length > 0
    }

    private func chooseFiles() {
        guard let workspacePath else { return }
        let panel = NSOpenPanel()
        panel.canChooseDirectories = false
        panel.canChooseFiles = true
        panel.allowsMultipleSelection = true
        panel.directoryURL = URL(fileURLWithPath: workspacePath)
        panel.prompt = state.tr("Reference")
        if panel.runModal() == .OK {
            _ = addFileReferences(panel.urls)
        }
    }

    @discardableResult
    private func addFileReferences(_ urls: [URL]) -> Bool {
        guard let workspacePath else { return false }
        let paths = WorkspaceFileIndex.acceptedRelativePaths(urls: urls, rootPath: workspacePath)
        guard paths.count == urls.count else {
            referenceError = state.tr("Only files inside the current workspace can be referenced.")
            return false
        }
        referenceError = nil
        vm.inputText = ComposerInputParser.appendingFileReferences(paths, to: vm.inputText)
        focused = true
        return true
    }

    private var reasoningBinding: Binding<String> {
        Binding(get: { vm.reasoning }, set: { state.setReasoning($0) })
    }

    private var thinkingBinding: Binding<Bool> {
        Binding(get: { vm.thinkingVisible }, set: { state.setThinking($0) })
    }

    private static let commands: [ComposerSuggestion] = [
        .init(kind: .command, title: "/steer", detail: "Correct the current run", acceptsArgument: true),
        .init(kind: .command, title: "/queue", detail: "Run after the current turn", acceptsArgument: true),
        .init(kind: .command, title: "/stop", detail: "Stop the current run"),
        .init(kind: .command, title: "/retry", detail: "Retry an interrupted turn"),
        .init(kind: .command, title: "/clear", detail: "Clear conversation and queue"),
        .init(kind: .command, title: "/help", detail: "Show composer commands"),
    ]

    private struct WorkspaceIndexTaskID: Hashable {
        let projectId: String?
        let revision: UInt64
    }

    private struct SuggestionTaskID: Hashable {
        let query: String?
        let revision: UInt64
    }
}

private struct ComposerSuggestion: Identifiable {
    enum Kind { case file, command }
    let kind: Kind
    let title: String
    let detail: String
    var acceptsArgument = false
    var id: String { "\(kind)-\(title)" }
}

private struct ComposerSuggestions: View {
    @Environment(AppState.self) private var state
    let suggestions: [ComposerSuggestion]
    let onSelect: (ComposerSuggestion) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(suggestions) { suggestion in
                Button { onSelect(suggestion) } label: {
                    HStack(spacing: 8) {
                        Image(systemName: suggestion.kind == .file ? "doc.text" : "command")
                            .foregroundStyle(.secondary)
                            .frame(width: 16)
                        Text(suggestion.title).lineLimit(1)
                        Spacer()
                        Text(state.tr(suggestion.detail))
                            .font(.caption)
                            .foregroundStyle(.tertiary)
                    }
                    .padding(.horizontal, 9)
                    .padding(.vertical, 6)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
        }
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 8))
        .overlay(RoundedRectangle(cornerRadius: 8).stroke(.quaternary))
    }
}

private struct PromptQueuePanel: View {
    @Environment(AppState.self) private var state
    @Bindable var vm: SessionViewModel

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Label(
                    "\(state.tr("Queued prompts")) (\(vm.queuedPrompts.count))",
                    systemImage: "text.line.first.and.arrowtriangle.forward"
                )
                .font(.caption.weight(.semibold))
                Spacer()
                if vm.queuePaused {
                    Button(state.tr("Resume queue")) { vm.resumeQueue() }
                        .buttonStyle(.borderless)
                        .font(.caption)
                }
            }

            ForEach(Array(vm.queuedPrompts.enumerated()), id: \.element.id) { index, prompt in
                QueuedPromptRow(
                    prompt: prompt,
                    index: index,
                    count: vm.queuedPrompts.count,
                    onSave: { vm.updateQueuedPrompt(id: prompt.id, text: $0) },
                    onMove: { vm.moveQueuedPrompt(id: prompt.id, to: $0) },
                    onRemove: { vm.removeQueuedPrompt(id: prompt.id) }
                )
            }
        }
        .padding(8)
        .background(Color.accentColor.opacity(0.07), in: RoundedRectangle(cornerRadius: 8))
    }
}

private struct PendingSteersPanel: View {
    @Environment(AppState.self) private var state
    let prompts: [QueuedPromptDescriptor]

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            Label(
                "\(state.tr("Steering updates")) (\(prompts.count))",
                systemImage: "arrow.triangle.turn.up.right.diamond"
            )
            .font(.caption.weight(.semibold))
            ForEach(prompts) { prompt in
                HStack(spacing: 7) {
                    Image(systemName: "clock")
                        .font(.caption2)
                        .foregroundStyle(.tertiary)
                    Text(prompt.text).font(.caption).lineLimit(2)
                }
            }
        }
        .padding(8)
        .background(Color.orange.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
    }
}

private struct QueuedPromptRow: View {
    let prompt: QueuedPromptDescriptor
    let index: Int
    let count: Int
    let onSave: (String) -> Void
    let onMove: (Int) -> Void
    let onRemove: () -> Void
    @State private var draft: String

    init(
        prompt: QueuedPromptDescriptor,
        index: Int,
        count: Int,
        onSave: @escaping (String) -> Void,
        onMove: @escaping (Int) -> Void,
        onRemove: @escaping () -> Void
    ) {
        self.prompt = prompt
        self.index = index
        self.count = count
        self.onSave = onSave
        self.onMove = onMove
        self.onRemove = onRemove
        _draft = State(initialValue: prompt.text)
    }

    var body: some View {
        HStack(spacing: 6) {
            Text("\(index + 1)")
                .font(.caption2.monospacedDigit())
                .foregroundStyle(.secondary)
                .frame(width: 18)
            TextField("", text: $draft)
                .textFieldStyle(.plain)
                .font(.caption)
                .onSubmit { saveIfChanged() }
            Button { saveIfChanged() } label: { Image(systemName: "checkmark") }
                .buttonStyle(.borderless)
                .disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || draft == prompt.text)
            Button { onMove(index - 1) } label: { Image(systemName: "chevron.up") }
                .buttonStyle(.borderless)
                .disabled(index == 0)
            Button { onMove(index + 1) } label: { Image(systemName: "chevron.down") }
                .buttonStyle(.borderless)
                .disabled(index + 1 >= count)
            Button(role: .destructive, action: onRemove) { Image(systemName: "xmark") }
                .buttonStyle(.borderless)
        }
        .onChange(of: prompt.text) { _, value in draft = value }
    }

    private func saveIfChanged() {
        let text = draft.trimmingCharacters(in: .whitespacesAndNewlines)
        if !text.isEmpty, text != prompt.text { onSave(text) }
    }
}
