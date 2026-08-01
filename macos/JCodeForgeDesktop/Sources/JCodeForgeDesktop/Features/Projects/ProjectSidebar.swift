import SwiftUI
import AppKit
import BridgeClient

/// Left column: projects as sections, each listing its sessions (scanned from
/// `.jcodeforge/sessions`). "Open Folder" adds a project via NSOpenPanel and a
/// security-scoped bookmark (design §5.1, §5.2, §6.1).
struct ProjectSidebar: View {
    @Environment(AppState.self) private var state
    @FocusState private var listFocused: Bool

    var body: some View {
        @Bindable var state = state
        List(selection: $state.selectedSessionId) {
            ForEach(state.projects) { project in
                ProjectSection(project: project)
            }
        }
        .listStyle(.sidebar)
        .focused($listFocused)
        .safeAreaInset(edge: .bottom) {
            VStack(spacing: 0) {
                if let error = state.sessionDeleteError {
                    HStack(spacing: 6) {
                        Image(systemName: "exclamationmark.triangle.fill")
                            .foregroundStyle(.orange)
                            .font(.caption)
                        Text(state.tr("Delete failed") + ": " + error)
                            .font(.caption)
                            .lineLimit(2)
                        Spacer(minLength: 4)
                        Button {
                            state.sessionDeleteError = nil
                        } label: {
                            Image(systemName: "xmark")
                                .font(.caption2)
                        }
                        .buttonStyle(.borderless)
                        .help(state.tr("Dismiss"))
                    }
                    .padding(8)
                    .background(Color.orange.opacity(0.12))
                    Divider()
                }
                HStack {
                    Button {
                        state.openProjectPanel()
                    } label: {
                        Label(state.tr("Open Folder"), systemImage: "plus.viewfinder")
                    }
                    Spacer()
                    if state.bootstrap == .launching {
                        ProgressView().controlSize(.small)
                    }
                }
                .padding(10)
                .background(.regularMaterial)
            }
        }
        .navigationTitle("JCodeForge")
        .task(id: state.selectedSessionId) {
            guard let id = state.selectedSessionId,
                  let meta = findMeta(id) else { return }
            await state.activateSession(meta)
        }
        .onChange(of: state.focusRequestID) { _, _ in
            if state.focusTarget == .sidebar { listFocused = true }
        }
    }

    private func findMeta(_ id: String) -> SessionMeta? {
        for (_, metas) in state.sessionsByProject {
            if let meta = metas.first(where: { $0.id == id }) { return meta }
        }
        return nil
    }
}

private struct ProjectSection: View {
    @Environment(AppState.self) private var state
    let project: Project
    @State private var renamingMeta: SessionMeta?
    @State private var renameText: String = ""
    @State private var deletingMeta: SessionMeta?

    private var allSessions: [SessionMeta] { state.sessionsByProject[project.id] ?? [] }

    private var activeSessions: [SessionMeta] {
        allSessions.filter { !$0.archived }.sorted { a, b in
            if a.pinned != b.pinned { return a.pinned && !b.pinned }
            return a.updatedAt > b.updatedAt
        }
    }
    private var archivedSessions: [SessionMeta] {
        allSessions.filter { $0.archived }.sorted { $0.updatedAt > $1.updatedAt }
    }

    var body: some View {
        Section {
            ForEach(activeSessions) { meta in
                sessionRow(meta)
            }
            Button {
                state.selectProject(project.id)
                state.requestNewSession()
            } label: {
                Label(state.tr("New session"), systemImage: "plus")
            }
            .buttonStyle(.plain)
            .foregroundStyle(.tint)
            .disabled(state.creatingSessionProjectId != nil)
            if let error = state.sessionIndexErrors[project.id] {
                HStack(spacing: 5) {
                    Label(state.tr("History index unavailable"), systemImage: "exclamationmark.triangle")
                        .lineLimit(1)
                        .help(error)
                    Spacer(minLength: 4)
                    Button {
                        state.requestProjectIndexRefresh(project.id)
                    } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                    .buttonStyle(.borderless)
                    .help(state.tr("Retry"))
                }
                .font(.caption2)
                .foregroundStyle(.orange)
            }
            if !archivedSessions.isEmpty {
                DisclosureGroup("\(state.tr("Archived")) (\(archivedSessions.count))") {
                    ForEach(archivedSessions) { meta in
                        sessionRow(meta)
                    }
                }
            }
        } header: {
            HStack {
                Button {
                    state.selectProject(project.id)
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: "folder")
                        Text(project.name).fontWeight(.semibold)
                    }
                }
                .buttonStyle(.plain)
                .foregroundStyle(state.selectedProjectId == project.id ? Color.accentColor : .primary)
                Spacer()
                Menu {
                    Button(state.tr("Reveal workspace")) {
                        NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: project.workspacePath)])
                    }
                    Divider()
                    Button(state.tr("Remove from sidebar"), role: .destructive) {
                        state.removeProject(project.id)
                    }
                } label: {
                    Image(systemName: "ellipsis")
                }
                .menuStyle(.borderlessButton)
            }
        }
        .sheet(item: $renamingMeta) { meta in
            RenameSheet(
                title: $renameText,
                onCancel: { renamingMeta = nil },
                onConfirm: {
                    state.renameSession(meta.id, to: renameText)
                    renamingMeta = nil
                }
            )
        }
        .confirmationDialog(
            state.tr("Delete session"),
            isPresented: Binding(get: { deletingMeta != nil }, set: { if !$0 { deletingMeta = nil } }),
            titleVisibility: .visible
        ) {
            Button(state.tr("Delete"), role: .destructive) {
                if let m = deletingMeta { state.deleteSession(m.id) }
                deletingMeta = nil
            }
            Button(state.tr("Cancel"), role: .cancel) { deletingMeta = nil }
        } message: {
            Text(state.tr("Delete this session? The transcript file will be removed."))
        }
    }

    @ViewBuilder
    private func sessionRow(_ meta: SessionMeta) -> some View {
        SessionRow(meta: meta, statusModel: state.sessionStatusModel(for: meta.id))
            .tag(meta.id)
            .contextMenu {
                Button(state.tr("Rename")) {
                    renameText = meta.title
                    renamingMeta = meta
                }
                Button(meta.pinned ? state.tr("Unpin") : state.tr("Pin")) {
                    state.setPinned(meta.id, pinned: !meta.pinned)
                }
                Button(meta.archived ? state.tr("Unarchive") : state.tr("Archive")) {
                    state.setArchived(meta.id, archived: !meta.archived)
                }
                Divider()
                Button(state.tr("Copy session ID")) {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(meta.id, forType: .string)
                }
                Button(state.tr("Reveal transcript in Finder")) {
                    NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: meta.transcriptPath)])
                }
                Divider()
                Button(state.tr("Delete"), role: .destructive) { deletingMeta = meta }
            }
    }
}

private struct RenameSheet: View {
    @Environment(AppState.self) private var state
    @Binding var title: String
    let onCancel: () -> Void
    let onConfirm: () -> Void

    var body: some View {
        VStack(spacing: 12) {
            Text(state.tr("Rename")).font(.headline)
            TextField(state.tr("New name"), text: $title)
                .textFieldStyle(.roundedBorder)
                .onSubmit(onConfirm)
            HStack {
                Spacer()
                Button(state.tr("Cancel"), role: .cancel) { onCancel() }
                    .keyboardShortcut(.cancelAction)
                Button(state.tr("OK")) { onConfirm() }
                    .keyboardShortcut(.defaultAction)
            }
        }
        .padding(16)
        .frame(minWidth: 340)
    }
}

private struct SessionRow: View {
    let meta: SessionMeta
    let statusModel: SessionStatusModel?
    @Environment(AppState.self) private var state

    private var liveState: BridgeProtocol.SessionState {
        statusModel?.value ?? meta.stateHint
    }

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            statusIcon
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 4) {
                    if meta.pinned {
                        Image(systemName: "pin.fill").font(.caption2).foregroundStyle(.orange)
                    }
                    Text(meta.title).lineLimit(1).font(.callout)
                    .strikethrough(meta.archived, color: .secondary)
                }
                HStack(spacing: 6) {
                    Text(meta.updatedAt, style: .relative).font(.caption2).foregroundStyle(.secondary)
                    if liveState == .waitingApproval {
                        Text(state.tr("approval")).font(.caption2).foregroundStyle(.orange)
                    }
                }
            }
            Spacer()
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(meta.title), \(state.tr(DesignSystem.statusLabel(liveState)))")
    }

    @ViewBuilder
    private var statusIcon: some View {
        let icon = Image(systemName: DesignSystem.statusSymbol(liveState))
            .foregroundStyle(DesignSystem.statusColor(liveState))
            .font(.caption)
            .frame(width: 16)
        if liveState == .running {
            icon.symbolEffect(.variableColor.iterative, options: .repeating)
        } else {
            icon
        }
    }
}
