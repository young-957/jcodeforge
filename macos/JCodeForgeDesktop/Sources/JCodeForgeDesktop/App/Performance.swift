import Foundation
import os
import os.signpost

/// os_signpost instrumentation for the conversation deletion flow.
///
/// Open Instruments' Points-of-Interest track (subsystem
/// `dev.jcodeforge.desktop`, category `ConversationDeletion`) to see the delete
/// pipeline as nested intervals that share one signpost ID:
///
/// - `deletion.total`        - whole operation, from click to persisted removal
/// - `deletion.uiRemoval`    - MainActor work that removes the sidebar row
///                              (this is the click-to-UI-vanish window)
/// - `deletion.uiCommitOpportunity` - next MainActor scheduling opportunity
/// - `deletion.bridgeDelete` - host close + lock release + transcript delete
/// - `deletion.storeEnqueue` - enqueue persisted override/pref cleanup writes
///
/// There is deliberately no `deletion.refresh` interval: the old full
/// `refreshAllSessionIndexes` round trip was removed so the row vanishes without
/// re-listing every project's sessions. Keeping this enum distinct from the
/// Bridge runtime's own logging lets the deletion timeline be filtered in isolation.
enum DeletionMetrics {
    static let signposter = OSSignposter(
        logHandle: OSLog(subsystem: "dev.jcodeforge.desktop", category: "ConversationDeletion")
    )
}

/// Streaming-pipeline signposts. In Instruments, count the events to verify
/// the coalescer is doing its job and that Markdown parsing no longer grows
/// with the reply length:
/// - `streaming.networkDelta` - one per raw text/thinking delta received
/// - `streaming.flush`        - one per coalesced snapshot applied to the UI
/// - `streaming.autoScroll`   - one per follow-the-output scroll
/// `networkDelta` must be far larger than `flush` (e.g. 1500 vs ~180).
enum StreamingMetrics {
    static let signposter = OSSignposter(
        logHandle: OSLog(subsystem: "dev.jcodeforge.desktop", category: "Streaming")
    )
}

/// Markdown signposts. `markdown.parse` should fire roughly once per stable
/// segment (not once per 32ms flush) after the EquatableView split; counting it
/// during a long stream proves stable segments are not re-parsed.
enum MarkdownMetrics {
    static let signposter = OSSignposter(
        logHandle: OSLog(subsystem: "dev.jcodeforge.desktop", category: "Markdown")
    )
}
