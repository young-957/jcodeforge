import Foundation
import Observation
import BridgeClient
import ConversationCore

/// Stable reference for one timeline entry. Streaming mutates only the active
/// object, so historical rows are not replaced as the transcript grows.
@Observable
final class ConversationItem: Identifiable, @unchecked Sendable {
    let id: UUID
    var kind: Kind

    enum Kind {
        case user(String)
        case assistant(StreamingMarkdownDocument)
        case thinking(StreamingTextDocument)
        case tool(ToolCallState)
        case permission(PermissionRequestedPayload, resolved: BridgeProtocol.PermissionResponse?)
        case systemNotice(String)
        case errorNotice(String)
    }

    init(id: UUID = UUID(), kind: Kind) {
        self.id = id
        self.kind = kind
    }

    static func make(_ kind: Kind, id: UUID = UUID()) -> ConversationItem {
        ConversationItem(id: id, kind: kind)
    }

    static func assistant(_ text: String, streaming: Bool, id: UUID = UUID()) -> ConversationItem {
        make(.assistant(StreamingMarkdownDocument(text: text, streaming: streaming)), id: id)
    }

    static func thinking(_ text: String, streaming: Bool, id: UUID = UUID()) -> ConversationItem {
        make(.thinking(StreamingTextDocument(text: text, streaming: streaming)), id: id)
    }

    /// Constant-time approximation used to cap the live SwiftUI timeline by
    /// content as well as row count. A single 100K response should not make the
    /// view eagerly materialize another megabyte of historical rich text.
    var presentationUTF8Count: Int {
        switch kind {
        case .user(let text), .systemNotice(let text), .errorNotice(let text):
            text.utf8.count
        case .assistant(let document):
            document.sourceUTF8Count
        case .thinking(let document):
            // Thinking is collapsed by default; retain a small layout estimate.
            min(document.sourceUTF8Count, 1_024)
        case .tool(let state):
            state.started.description.utf8.count
        case .permission(let payload, _):
            payload.description.utf8.count
        }
    }
}

/// A single tool call that transitions from running to completed. The started
/// and completed events are merged onto one card by `toolCallId` so the UI shows
/// one compact row per call instead of two.
struct ToolCallState {
    let started: ToolStartedPayload
    var completed: ToolCompletedPayload?

    var isRunning: Bool { completed == nil }
}

/// A completed tool call's output, surfaced to the Console inspector. Maintained
/// as a derived array on the view model (updated when `toolCompleted` arrives)
/// so the Console tab doesn't re-scan every conversation item on each streaming
/// flush, and so rows keep a stable identity instead of an array index.
struct ToolOutputRow: Identifiable, Equatable, Sendable {
    let id: String      // toolCallId
    let name: String
    let output: String
}
