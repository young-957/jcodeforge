import SwiftUI
import BridgeClient

/// Menu Bar commands and keyboard shortcuts. Every toolbar action is mirrored
/// here so it stays reachable when the toolbar is hidden (design §6.2, §6.5).
struct AppCommands: Commands {
    let state: AppState

    var body: some Commands {
        CommandGroup(replacing: .newItem) {
            Button(state.tr("New Session")) { state.requestNewSession() }
                .keyboardShortcut("n", modifiers: .command)
                .disabled(state.selectedProjectId == nil || state.creatingSessionProjectId != nil)
            Button(state.tr("Open Project…")) { state.openProjectPanel() }
                .keyboardShortcut("o", modifiers: [.command, .shift])
        }

        CommandGroup(after: .toolbar) {
            Button(state.tr("Stop")) { state.selectedSessionVM?.stop() }
                .keyboardShortcut(".", modifiers: .command)
                .disabled(state.selectedSessionVM?.isRunning != true)
            Button(state.tr("Send")) { state.selectedSessionVM?.send() }
                .keyboardShortcut(.return, modifiers: .command)
                .disabled(state.selectedSessionVM == nil)
            Divider()
            Button(state.tr("Changes")) { state.showInspector(.changes) }
                .keyboardShortcut("d", modifiers: [.command, .shift])
            Button(state.tr("Terminal / Console")) { state.showInspector(.console) }
                .keyboardShortcut("t", modifiers: [.command, .option])
        }

        CommandGroup(after: .windowArrangement) {
            Button(state.tr("Focus Sidebar")) { state.requestFocus(.sidebar) }
                .keyboardShortcut("1", modifiers: .command)
            Button(state.tr("Focus Conversation")) { state.requestFocus(.conversation) }
                .keyboardShortcut("2", modifiers: .command)
            Button(state.tr("Toggle Inspector")) { state.inspectorPresented.toggle() }
                .keyboardShortcut("3", modifiers: .command)
        }

        CommandGroup(replacing: .help) {
            Button(state.tr("JCodeForge Help")) {
                if let url = URL(string: "https://developer.apple.com/design/human-interface-guidelines/designing-for-macos") {
                    NSWorkspace.shared.open(url)
                }
            }
        }
    }
}
