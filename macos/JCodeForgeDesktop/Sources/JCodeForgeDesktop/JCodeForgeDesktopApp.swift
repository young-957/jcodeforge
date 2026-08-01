import SwiftUI
import AppKit

@main
struct JCodeForgeDesktopApp: App {
    @NSApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @State private var state = AppState()

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environment(state)
                .preferredColorScheme(colorScheme(for: state.settings.appearance))
                .frame(minWidth: 920, minHeight: 620)
        }
        .defaultSize(width: 1280, height: 820)
        .commands { AppCommands(state: state) }

        Settings {
            SettingsView()
                .environment(state)
        }
    }

    private func colorScheme(for appearance: String) -> ColorScheme? {
        switch appearance {
        case "dark": return .dark
        case "light": return .light
        default: return nil
        }
    }
}

/// Forces the app to the foreground when launched as a bare `swift run` binary,
/// so windows accept keyboard input and the Settings window becomes interactive.
final class AppDelegate: NSObject, NSApplicationDelegate {
    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.regular)
        NSApp.activate(ignoringOtherApps: true)
    }
    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag {
            for window in sender.windows {
                window.makeKeyAndOrderFront(nil)
            }
        }
        return true
    }
}

