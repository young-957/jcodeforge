import Foundation
import Testing
import BridgeClient
@testable import JCodeForgeDesktop

@Suite struct AppStatePerformanceTests {
    @Test @MainActor
    func failedDeleteRollsBackRowSelectionAndViewModel() async {
        let project = Project(name: "Fixture", workspacePath: "/tmp/jcodeforge-fixture")
        let state = AppState(
            bridge: BridgeClient(),
            settings: .defaults,
            projects: [project],
            sessionPrefs: [:],
            sessionOverrides: [:]
        )
        let first = SessionMeta(
            id: "first", projectId: project.id, transcriptPath: "/tmp/first.jsonl",
            updatedAt: Date(timeIntervalSince1970: 1), title: "First"
        )
        let deleted = SessionMeta(
            id: "deleted", projectId: project.id, transcriptPath: "/tmp/deleted.jsonl",
            updatedAt: Date(timeIntervalSince1970: 2), title: "Deleted"
        )
        let last = SessionMeta(
            id: "last", projectId: project.id, transcriptPath: "/tmp/last.jsonl",
            updatedAt: Date(timeIntervalSince1970: 3), title: "Last"
        )
        state.sessionsByProject[project.id] = [first, deleted, last]
        let originalVM = state.selectSession(
            deleted.id,
            model: "fixture-model",
            transcriptPath: deleted.transcriptPath
        )

        state.deleteSession(deleted.id)

        // The Bridge is intentionally not launched. Optimistic state must be
        // visible before the asynchronous hostClosed failure is delivered.
        #expect(state.sessionsByProject[project.id]?.map(\.id) == ["first", "last"])
        // Sidebar order is Last, Deleted, First; selecting the row now occupying
        // Deleted's visible position therefore chooses First.
        #expect(state.selectedSessionId == "first")
        #expect(state.sessionViewModels[deleted.id] == nil)

        for _ in 0..<50 where state.sessionDeleteError == nil {
            await Task.yield()
        }

        #expect(state.sessionsByProject[project.id]?.contains(where: { $0.id == deleted.id }) == true)
        #expect(state.selectedSessionId == deleted.id)
        #expect(state.sessionViewModels[deleted.id] === originalVM)
        #expect(state.sessionDeleteError != nil)
    }

    @Test @MainActor
    func deletingOneRowPreservesAllOtherStableIDs() async {
        let project = Project(name: "Fixture", workspacePath: "/tmp/jcodeforge-fixture")
        let state = AppState(
            bridge: BridgeClient(), settings: .defaults, projects: [project],
            sessionPrefs: [:], sessionOverrides: [:]
        )
        let rows = (0..<20).map {
            SessionMeta(
                id: "session-\($0)", projectId: project.id,
                transcriptPath: "/tmp/session-\($0).jsonl",
                updatedAt: Date(timeIntervalSince1970: TimeInterval($0)),
                title: "Session \($0)"
            )
        }
        state.sessionsByProject[project.id] = rows

        state.deleteSession("session-10")

        let remaining = state.sessionsByProject[project.id] ?? []
        #expect(remaining.count == 19)
        #expect(remaining.map(\.id) == rows.filter { $0.id != "session-10" }.map(\.id))

        // Let the intentionally unavailable Bridge finish its rollback so this
        // test never leaves an unowned deletion request behind.
        for _ in 0..<50 where state.sessionDeleteError == nil {
            await Task.yield()
        }
        #expect(state.sessionDeleteError != nil)
    }
}
