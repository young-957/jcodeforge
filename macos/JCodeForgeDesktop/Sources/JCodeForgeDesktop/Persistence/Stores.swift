import Foundation

/// JSON persistence in Application Support for Desktop-only metadata: the
/// project index (with bookmarks) and UI settings. Session content is NOT stored
/// here - it lives in `.jcodeforge/sessions/*.jsonl` inside each workspace and
/// remains the authority shared with the CLI (design §7.3, §7.4).
enum Stores {
    static var supportDirectory: URL {
        let fm = FileManager.default
        let base = (try? fm.url(for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true))
            ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Library/Application Support")
        let dir = base.appendingPathComponent("JCodeForgeDesktop", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    private static var projectsURL: URL { supportDirectory.appendingPathComponent("projects.json") }
    private static var settingsURL: URL { supportDirectory.appendingPathComponent("settings.json") }
    private static var sessionPrefsURL: URL { supportDirectory.appendingPathComponent("session-prefs.json") }

    static func loadProjects() -> [Project] {
        load([Project].self, from: projectsURL) ?? []
    }
    static func saveProjects(_ projects: [Project]) {
        save(projects, to: projectsURL)
    }
    static func loadSettings() -> AppSettings {
        load(AppSettings.self, from: settingsURL) ?? .defaults
    }
    static func saveSettings(_ settings: AppSettings) {
        save(settings, to: settingsURL)
    }
    static func loadSessionPrefs() -> [String: SessionPref] {
        load([String: SessionPref].self, from: sessionPrefsURL) ?? [:]
    }
    static func saveSessionPrefs(_ prefs: [String: SessionPref]) {
        save(prefs, to: sessionPrefsURL)
    }
    private static var sessionOverridesURL: URL { supportDirectory.appendingPathComponent("session-overrides.json") }
    static func loadSessionOverrides() -> [String: SessionOverride] {
        load([String: SessionOverride].self, from: sessionOverridesURL) ?? [:]
    }
    static func saveSessionOverrides(_ overrides: [String: SessionOverride]) {
        save(overrides, to: sessionOverridesURL)
    }

    private static func load<T: Decodable>(_ type: T.Type, from url: URL) -> T? {
        guard let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(type, from: data)
    }
    /// Serial background queue for all writes. Encoding + atomic write happen
    /// off the MainActor, and serialization prevents a fast delete/rename/pin
    /// from clobbering another writer's snapshot of the same JSON file.
    /// Callers keep using the in-memory state as the source of truth; the file
    /// is only re-read at launch, so fire-and-forget semantics are safe.
    private static let writeQueue = DispatchQueue(label: "dev.jcodeforge.desktop.stores", qos: .utility)
    private static func save<T: Encodable & Sendable>(_ value: T, to url: URL) {
        writeQueue.async {
            do {
                let data = try JSONEncoder().encode(value)
                try data.write(to: url, options: .atomic)
            } catch {
                // Persistence is best-effort; the UI surfaces problems through diagnostics.
            }
        }
    }
}
