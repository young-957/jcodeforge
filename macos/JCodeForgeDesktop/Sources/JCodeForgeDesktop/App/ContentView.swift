import SwiftUI
import BridgeClient

/// The three-column main window: projects/sessions sidebar, conversation detail,
/// and a hideable right inspector (Changes/Files/Console/Activity). Design §6.1.
struct ContentView: View {
    @Environment(AppState.self) private var state
    @Environment(\.openSettings) private var openSettings
    var body: some View {
        @Bindable var state = state
        NavigationSplitView {
            ProjectSidebar()
                .navigationSplitViewColumnWidth(min: 230, ideal: 270, max: 320)
        } detail: {
            ConversationPane()
                .inspector(isPresented: $state.inspectorPresented) {
                    InspectorPane(tab: $state.inspectorTab)
                        .inspectorColumnWidth(min: 320, ideal: 400, max: 520)
                }
        }
        .toolbar { toolbar }
        .overlay(alignment: .top) {
            if case .failed(let message) = state.bootstrap {
                BootstrapBanner(message: message)
                    .padding(.top, 8)
            }
        }
        .onAppear { state.launchBridgeIfNeeded() }
    }

    @ToolbarContentBuilder
    private var toolbar: some ToolbarContent {
        ToolbarItemGroup(placement: .primaryAction) {
            Button {
                state.requestNewSession()
            } label: {
                if state.creatingSessionProjectId != nil {
                    ProgressView()
                        .controlSize(.small)
                        .accessibilityLabel(state.tr("New session"))
                } else {
                    Label(state.tr("New session"), systemImage: "plus.circle")
                }
            }
            .help(state.tr("New session"))
            .disabled(state.creatingSessionProjectId != nil)

            if let vm = state.selectedSessionVM, vm.isRunning {
                Button {
                    vm.stop()
                } label: {
                    Label(state.tr("Stop"), systemImage: "stop.fill")
                }
                .help(state.tr("Stop"))
            }

            Picker(state.tr("Model"), selection: modelBinding) {
                ForEach(state.models) { model in
                    Text(model.displayName).tag(model.id)
                }
                if let selected = state.selectedSessionVM?.selectedModel,
                   !selected.isEmpty,
                   !state.models.contains(where: { $0.id == selected }) {
                    Text(selected).tag(selected)
                } else if state.models.isEmpty {
                    Text(state.tr("Model")).tag("")
                }
            }
            .help(state.tr("Model"))

            Picker(state.tr("Reasoning"), selection: reasoningBinding) {
                ForEach(["auto", "low", "medium", "high"], id: \.self) { Text($0.capitalized).tag($0) }
            }
            .help(state.tr("Reasoning"))

            Picker(state.tr("Permission"), selection: permissionBinding) {
                Text(state.tr("Plan")).tag("plan")
                Text(state.tr("Default")).tag("default")
                Text(state.tr("Accept edits")).tag("accept_edits")
                Text(state.tr("Bypass")).tag("bypass")
            }
            .help(state.tr("Permission"))

            Button {
                state.inspectorPresented.toggle()
            } label: {
                Label(state.tr("Inspector"), systemImage: "sidebar.trailing")
            }
            .help(state.tr("Inspector"))

            Button {
                openSettings()
            } label: {
                Label(state.tr("Settings"), systemImage: "gearshape")
            }
            .help(state.tr("Settings"))
        }
    }

    private var modelBinding: Binding<String> {
        Binding(
            get: { state.selectedSessionVM?.selectedModel ?? state.models.first?.id ?? "" },
            set: { state.selectedSessionVM?.changeModel($0) }
        )
    }
    private var reasoningBinding: Binding<String> {
        Binding(
            get: { state.selectedSessionVM?.reasoning ?? state.settings.defaultReasoning },
            set: { state.setReasoning($0) }
        )
    }
    private var permissionBinding: Binding<String> {
        Binding(
            get: { state.selectedSessionVM?.permissionMode ?? state.settings.defaultPermissionMode },
            set: { state.setPermissionMode($0) }
        )
    }
}

enum InspectorTab: String, CaseIterable, Identifiable {
    case changes, files, console, activity
    var id: String { rawValue }
    var labelKey: String {
        switch self {
        case .changes: return "Changes"
        case .files: return "Files"
        case .console: return "Console"
        case .activity: return "Activity"
        }
    }
    var symbol: String {
        switch self {
        case .changes: return "doc.text.magnifyingglass"
        case .files: return "doc.text"
        case .console: return "terminal"
        case .activity: return "waveform"
        }
    }
}

private struct BootstrapBanner: View {
    let message: String
    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
            Text(message).font(.callout)
            Spacer(minLength: 0)
        }
        .padding(10)
        .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 9))
        .padding(.horizontal)
        .shadow(radius: 4)
    }
}
