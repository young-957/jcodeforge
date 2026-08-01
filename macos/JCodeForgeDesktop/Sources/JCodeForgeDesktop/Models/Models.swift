import Foundation
import Observation
import BridgeClient

/// A project is a Desktop-only index entry over a workspace directory. Session
/// content lives in `.jcodeforge/sessions/*.jsonl` inside the workspace; the
/// project record here only stores metadata, defaults, and the security-scoped
/// bookmark (design §5.2, §7.3).
struct Project: Identifiable, Codable, Hashable, Sendable {
    var id: String
    var name: String
    var workspacePath: String
    var bookmarkData: Data?
    var defaultProviderId: String?
    var defaultModel: String
    var defaultReasoning: String
    var defaultThinkingVisible: Bool
    var defaultPermissionMode: String
    var lastOpened: Date

    init(
        id: String = UUID().uuidString,
        name: String,
        workspacePath: String,
        bookmarkData: Data? = nil,
        defaultProviderId: String? = nil,
        defaultModel: String = "",
        defaultReasoning: String = "auto",
        defaultThinkingVisible: Bool = false,
        defaultPermissionMode: String = "default",
        lastOpened: Date = Date()
    ) {
        self.id = id
        self.name = name
        self.workspacePath = workspacePath
        self.bookmarkData = bookmarkData
        self.defaultProviderId = defaultProviderId
        self.defaultModel = defaultModel
        self.defaultReasoning = defaultReasoning
        self.defaultThinkingVisible = defaultThinkingVisible
        self.defaultPermissionMode = defaultPermissionMode
        self.lastOpened = lastOpened
    }
}

/// A provider configuration. The API key is stored separately in Keychain under
/// `keychainAccount`; this record only holds non-secret metadata (design §7.5).
struct ProviderConfig: Identifiable, Codable, Hashable, Sendable {
    var id: String
    var name: String
    var provider: String       // "anthropic" | "openai" | "deepseek"
    var baseUrl: String
    var authMode: String       // anthropic: "bearer" | "api_key"
    var apiVersion: String
    var model: String
    var keychainAccount: String

    init(
        id: String = UUID().uuidString,
        name: String,
        provider: String,
        baseUrl: String,
        authMode: String = "api_key",
        apiVersion: String = "2023-06-01",
        model: String,
        keychainAccount: String
    ) {
        self.id = id
        self.name = name
        self.provider = provider
        self.baseUrl = baseUrl
        self.authMode = authMode
        self.apiVersion = apiVersion
        self.model = model
        self.keychainAccount = keychainAccount
    }
}

/// First-party provider defaults offered by the settings UI. Presets contain
/// no credentials and remain editable before they are persisted.
enum ProviderPreset: Sendable {
    case volcengineArk
    case anthropic
    case deepSeek

    var name: String {
        switch self {
        case .volcengineArk: "Volcengine Ark Coding"
        case .anthropic: "Anthropic"
        case .deepSeek: "DeepSeek"
        }
    }

    var provider: String {
        switch self {
        case .volcengineArk, .anthropic: "anthropic"
        case .deepSeek: "deepseek"
        }
    }

    var baseURL: String {
        switch self {
        case .volcengineArk: "https://ark.cn-beijing.volces.com/api/coding"
        case .anthropic: "https://api.anthropic.com"
        case .deepSeek: "https://api.deepseek.com"
        }
    }

    var authMode: String {
        switch self {
        case .volcengineArk: "bearer"
        case .anthropic, .deepSeek: "api_key"
        }
    }

    var model: String {
        switch self {
        case .volcengineArk: "doubao-seed-2.1-turbo"
        case .anthropic: "claude-sonnet-5"
        case .deepSeek: "deepseek-v4-flash"
        }
    }
}

/// Persisted defaults and runtime overrides (design §5.10).
struct AppSettings: Codable, Sendable {
    var providers: [ProviderConfig] = []
    var defaultProviderId: String?
    var defaultReasoning: String = "auto"
    var defaultThinkingVisible: Bool = false
    var defaultPermissionMode: String = "default"
    var maxTurns: Int = 30
    var maxTokens: Int = 8192
    var javaPath: String?
    var jarPath: String?
    var appearance: String = "system"   // system | light | dark
    var language: Language = .zh        // UI language (zh | en)
    var fontSize: Double = 14
    var monoFont: String = "SF Mono"

    static let defaults = AppSettings()
}

/// Per-session UI/runtime preferences that are NOT stored in the JSONL transcript
/// (reasoning effort and thinking-display toggle). Each session remembers its own
/// values, independent of the global defaults and of other sessions.
struct SessionPref: Codable {
    var reasoning: String
    var thinkingVisible: Bool
}

/// Lightweight session metadata scanned from the workspace session directory.
/// The full history is loaded by the Bridge on `session.resume`.
struct SessionMeta: Identifiable, Hashable, Sendable {
    var id: String            // transcript filename without .jsonl
    var projectId: String
    var transcriptPath: String
    var updatedAt: Date
    var title: String
    var stateHint: BridgeProtocol.SessionState
    var archived: Bool = false
    var pinned: Bool = false

    init(id: String, projectId: String, transcriptPath: String, updatedAt: Date, title: String, stateHint: BridgeProtocol.SessionState = .idle, archived: Bool = false, pinned: Bool = false) {
        self.id = id
        self.projectId = projectId
        self.transcriptPath = transcriptPath
        self.updatedAt = updatedAt
        self.title = title
        self.stateHint = stateHint
        self.archived = archived
        self.pinned = pinned
    }
}

/// Desktop-side overrides for a session that the transcript itself does not
/// store: a custom display title, archived flag, and pin flag (design §5.2).
/// Keyed by sessionId in `session-overrides.json`.
struct SessionOverride: Codable {
    var customTitle: String?
    var archived: Bool = false
    var pinned: Bool = false
}

/// Stable, per-row observation boundary. Sidebar rows observe only this object,
/// so adding or removing an unrelated SessionViewModel cannot invalidate every
/// row through the root AppState registry.
@Observable
@MainActor
final class SessionStatusModel {
    var value: BridgeProtocol.SessionState

    init(_ value: BridgeProtocol.SessionState = .idle) {
        self.value = value
    }
}
