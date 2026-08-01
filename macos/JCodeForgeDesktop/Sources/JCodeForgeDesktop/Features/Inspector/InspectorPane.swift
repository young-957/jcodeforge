import SwiftUI
import BridgeClient

/// Right inspector with four tabs: Changes, Files, Console, Activity (design §6.1).
struct InspectorPane: View {
    @Environment(AppState.self) private var state
    @Binding var tab: InspectorTab

    var body: some View {
        VStack(spacing: 0) {
            Picker(state.tr("Inspector"), selection: $tab) {
                ForEach(InspectorTab.allCases) { t in
                    Label(state.tr(t.labelKey), systemImage: t.symbol).tag(t)
                }
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .padding(8)
            Divider()
            switch tab {
            case .changes: ChangesInspector()
            case .files: FilesBrowser()
            case .console: ConsoleView()
            case .activity: ActivityView()
            }
        }
        .frame(maxHeight: .infinity)
    }
}

// MARK: - Changes

struct ChangesInspector: View {
    @Environment(AppState.self) private var state
    @State private var diff: DiffSnapshot?
    @State private var loading = false
    @State private var error: String?
    @State private var refreshRevision: UInt64 = 0

    private var loadID: String {
        "\(state.selectedProjectId ?? "none")|\(state.bootstrap == .ready)|\(refreshRevision)"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                if let diff {
                    Text("\(String(format: state.tr("%d changed"), diff.files.count)) · +\(diff.totalAdded) −\(diff.totalDeleted)")
                        .font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                Button { refreshRevision &+= 1 } label: { Image(systemName: "arrow.clockwise") }
                    .help(state.tr("Refresh diff"))
            }
            .padding(8)
            Divider()
            if state.selectedProjectId == nil {
                EmptyState(
                    symbol: "folder",
                    title: state.tr("No project"),
                    message: state.tr("Select a project to browse files.")
                )
            } else if state.bootstrap == .launching || state.bootstrap == .notStarted {
                ProgressView().padding()
            } else if loading {
                ProgressView().padding()
            } else if let error {
                Text(error).font(.callout).foregroundStyle(.red).padding()
            } else if let diff {
                if !diff.isRepository && diff.error != nil {
                    Text(state.tr("Not a git repository")).font(.callout).foregroundStyle(.secondary).padding()
                } else {
                    List {
                        ForEach(diff.files) { file in
                            HStack {
                                Image(systemName: statusSymbol(file.status))
                                    .foregroundStyle(statusColor(file.status))
                                    .frame(width: 16)
                                Text(file.path).lineLimit(1).font(.caption)
                            }
                        }
                    }
                    .listStyle(.plain)
                    Divider()
                    UnifiedDiffView(text: diff.unifiedDiff)
                }
            } else {
                EmptyState(
                    symbol: "doc.text.magnifyingglass",
                    title: state.tr("No changes loaded"),
                    message: state.tr("Refresh to see the working-tree diff.")
                )
            }
        }
        .task(id: loadID) {
            guard state.bootstrap == .ready, state.selectedProjectId != nil else { return }
            if diff == nil { await load() }
        }
    }

    private func load() async {
        guard state.bootstrap == .ready, state.selectedProjectId != nil else { return }
        loading = true
        defer { loading = false }
        do {
            diff = try await state.bridge.diffSnapshot(projectId: state.selectedProjectId)
            error = nil
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func statusSymbol(_ status: String) -> String {
        switch status {
        case "added": return "plus.circle"
        case "deleted": return "minus.circle"
        case "untracked": return "questionmark.circle"
        case "renamed": return "arrow.triangle.2.circlepath"
        default: return "pencil.circle"
        }
    }
    private func statusColor(_ status: String) -> Color {
        switch status {
        case "added", "untracked": return .green
        case "deleted": return .red
        default: return .orange
        }
    }
}

// MARK: - Files (read-only, Phase 1)

struct FilesBrowser: View {
    @Environment(AppState.self) private var state
    var body: some View {
        if let project = state.selectedProject {
            FileList(project: project)
        } else {
            EmptyState(symbol: "doc.text", title: state.tr("No project"), message: state.tr("Select a project to browse files."))
        }
    }
}

private struct FileList: View {
    @Environment(AppState.self) private var state
    let project: Project

    private var entries: [String] {
        state.workspaceFilesByProject[project.id] ?? []
    }

    var body: some View {
        VStack(spacing: 0) {
            if let error = state.workspaceFileIndexErrors[project.id] {
                HStack(spacing: 6) {
                    Label(state.tr("Workspace index unavailable"), systemImage: "exclamationmark.triangle")
                        .help(error)
                    Spacer()
                    Button(state.tr("Retry")) {
                        state.requestProjectIndexRefresh(project.id)
                    }
                    .buttonStyle(.borderless)
                }
                .font(.caption)
                .foregroundStyle(.orange)
                .padding(8)
                Divider()
            }
            List {
                ForEach(entries, id: \.self) { relativePath in
                    HStack {
                        Image(systemName: "doc")
                        Text(relativePath)
                            .lineLimit(1)
                            .font(.caption)
                        Spacer()
                    }
                    .contentShape(Rectangle())
                    .contextMenu {
                        Button("Reveal in Finder") {
                            let entry = URL(fileURLWithPath: project.workspacePath)
                                .appendingPathComponent(relativePath)
                            NSWorkspace.shared.activateFileViewerSelecting([entry])
                        }
                    }
                }
            }
            .listStyle(.plain)
        }
    }
}

// MARK: - Console (tool output)

struct ConsoleView: View {
    @Environment(AppState.self) private var state
    var body: some View {
        if let vm = state.selectedSessionVM {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 10) {
                    if vm.toolOutputs.isEmpty {
                        Text(state.tr("No tool output yet.")).font(.caption).foregroundStyle(.secondary).padding()
                    }
                    ForEach(vm.toolOutputs) { output in
                        VStack(alignment: .leading, spacing: 4) {
                            Text("$ \(output.name)").font(.caption).foregroundStyle(.secondary)
                            Text(output.output).font(.system(.caption, design: .monospaced))
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(6)
                                .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 6))
                                .textSelection(.enabled)
                        }
                    }
                }
                .padding(8)
            }
        } else {
            EmptyState(symbol: "terminal", title: state.tr("No session"), message: state.tr("Select a session to see tool output."))
        }
    }
}

// MARK: - Activity

struct ActivityView: View {
    @Environment(AppState.self) private var state
    var body: some View {
        if let vm = state.selectedSessionVM {
            VStack(alignment: .leading, spacing: 8) {
                LabeledContent(state.tr("State"), value: state.tr(DesignSystem.statusLabel(vm.state)))
                LabeledContent(state.tr("Model"), value: vm.selectedModel)
                LabeledContent(state.tr("Reasoning"), value: vm.reasoning)
                LabeledContent(state.tr("Thinking"), value: vm.thinkingVisible ? state.tr("shown") : state.tr("hidden"))
                LabeledContent(state.tr("Usage"), value: vm.usageText.isEmpty ? "-" : vm.usageText)
                LabeledContent(state.tr("Items"), value: "\(vm.items.count)")
                Spacer()
                if let err = vm.lastError {
                    Text(err).font(.caption).foregroundStyle(.red)
                }
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
        } else {
            EmptyState(symbol: "waveform", title: state.tr("No session"), message: state.tr("Select a session to inspect activity."))
        }
    }
}
