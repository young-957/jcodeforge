import Foundation
import SwiftUI
import AppKit
import os.signpost
import BridgeClient

enum BootstrapState: Equatable {
    case notStarted
    case launching
    case ready
    case failed(String)
}

enum AppFocusTarget: Equatable, Sendable {
    case sidebar
    case conversation
}

/// The application root model. Owns the Bridge client, the project index, the
/// per-session view models, and persisted settings. All mutations are MainActor.
@Observable
@MainActor
final class AppState {
    let bridge: BridgeClient
    var runtimeState: BridgeRuntimeState = .notStarted
    var bootstrap: BootstrapState = .notStarted

    var settings: AppSettings
    var projects: [Project]
    var sessionsByProject: [String: [SessionMeta]] = [:]
    var workspaceFilesByProject: [String: [String]] = [:]
    var workspaceFileIndexRevisions: [String: UInt64] = [:]
    var sessionIndexErrors: [String: String] = [:]
    var workspaceFileIndexErrors: [String: String] = [:]
    /// Surfaced in the sidebar when a session delete fails and the row is
    /// rolled back. `nil` means no pending error.
    var sessionDeleteError: String?
    var providerCredentialError: String?
    var creatingSessionProjectId: String?
    var inspectorPresented = true
    var inspectorTab: InspectorTab = .changes
    var focusTarget: AppFocusTarget?
    var focusRequestID: UInt64 = 0
    var sessionPrefs: [String: SessionPref] = [:]
    var sessionOverrides: [String: SessionOverride] = [:]

    var selectedProjectId: String?
    var selectedSessionId: String? {
        didSet {
            if selectedSessionId != oldValue {
                selectedSessionVM = selectedSessionId.flatMap { sessionViewModels[$0] }
            }
        }
    }
    private(set) var selectedSessionVM: SessionViewModel?
    @ObservationIgnored var sessionViewModels: [String: SessionViewModel] = [:]
    @ObservationIgnored private var sessionStatusModels: [String: SessionStatusModel] = [:]
    @ObservationIgnored private var sessionLastAccess: [String: UInt64] = [:]
    @ObservationIgnored private var sessionAccessCounter: UInt64 = 0
    @ObservationIgnored private var sessionEvictions: [String: SessionEviction] = [:]
    var models: [ModelDescriptor] = []

    private var openedProjects = Set<String>()
    @ObservationIgnored private var projectOpenTasks: [String: Task<ProjectOpenOutcome, Never>] = [:]
    @ObservationIgnored private var projectRefreshTasks: [String: OwnedVoidTask] = [:]
    private var resolvedWorkspaceURLs: [String: URL] = [:]
    private var stateObserver: Task<Void, Never>?
    private var initializationTask: Task<Void, Never>?
    private var projectSelectionTask: Task<Void, Never>?
    private var newSessionTask: Task<Void, Never>?
    private var deletionTasks: [String: Task<Void, Never>] = [:]
    private let maximumCachedSessionViewModels = 12

    private enum ProjectOpenOutcome: Sendable {
        case opened
        case failed(String)
    }

    private struct OwnedVoidTask {
        let generation: UUID
        let task: Task<Void, Never>
    }

    private final class SessionEviction {
        let generation: UUID
        let viewModel: SessionViewModel
        let closeTask: Task<Bool, Never>
        var completionTask: Task<Void, Never>?

        init(generation: UUID, viewModel: SessionViewModel, closeTask: Task<Bool, Never>) {
            self.generation = generation
            self.viewModel = viewModel
            self.closeTask = closeTask
        }
    }

    private static let fractionalBridgeDateFormatter: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()

    private static let bridgeDateFormatter = ISO8601DateFormatter()

    init(
        bridge: BridgeClient = BridgeClient(),
        settings: AppSettings? = nil,
        projects: [Project]? = nil,
        sessionPrefs: [String: SessionPref]? = nil,
        sessionOverrides: [String: SessionOverride]? = nil
    ) {
        self.bridge = bridge
        self.settings = settings ?? Stores.loadSettings()
        self.projects = projects ?? Stores.loadProjects()
        self.sessionPrefs = sessionPrefs ?? Stores.loadSessionPrefs()
        self.sessionOverrides = sessionOverrides ?? Stores.loadSessionOverrides()
        for project in self.projects {
            sessionsByProject[project.id] = []
        }
        // A single-project install should be immediately usable after launch.
        // The selected project is navigation state, not a persisted preference,
        // so default to the first saved workspace instead of making New Session
        // silently do nothing until its section header is clicked.
        self.selectedProjectId = self.projects.first?.id
    }

    var selectedProject: Project? {
        projects.first(where: { $0.id == selectedProjectId })
    }

    var currentSessions: [SessionMeta] {
        selectedProjectId.flatMap { sessionsByProject[$0] } ?? []
    }

    var defaultProvider: ProviderConfig? {
        if let id = settings.defaultProviderId {
            return settings.providers.first(where: { $0.id == id })
        }
        return settings.providers.first
    }

    // MARK: - Bridge lifecycle

    func launchBridgeIfNeeded() {
        guard bootstrap == .notStarted || bootstrap == .failed("") else { return }
        bootstrap = .launching
        // Security-scoped extensions must be active at Process.run() for the
        // Java child to inherit access to saved workspaces.
        activateStoredProjectBookmarks()
        let java = settings.javaPath.flatMap { FileManager.default.isExecutableFile(atPath: $0) ? $0 : nil }
            ?? RuntimeCoordinator.resolveJava()
        let jar = RuntimeCoordinator.resolveJar(explicit: settings.jarPath)
        guard let java, let jar else {
            bootstrap = .failed("Could not locate Java 21 or the Bridge JAR. Set them in Settings.")
            return
        }
        do {
            try bridge.runtime.launch(executable: java, arguments: RuntimeCoordinator.launchArguments(jarPath: jar))
        } catch {
            bootstrap = .failed("Failed to launch Java bridge: \(error.localizedDescription)")
            return
        }
        observeRuntimeState()
        initializationTask?.cancel()
        initializationTask = Task { [weak self] in
            await self?.initialize()
        }
    }

    private func observeRuntimeState() {
        stateObserver?.cancel()
        stateObserver = Task { [weak self] in
            guard let self else { return }
            for await state in self.bridge.runtime.stateChanges() {
                self.runtimeState = state
                if state == .terminated || state == .failed {
                    self.bootstrap = .failed("Java bridge stopped. Restart from the toolbar.")
                }
            }
        }
    }

    private func initialize() async {
        guard let provider = defaultProvider else {
            bootstrap = .failed("No provider configured. Add one in Settings.")
            return
        }
        await Keychain.migrateLegacyCredentials()
        guard let apiKey = await Keychain.get(account: provider.keychainAccount), !apiKey.isEmpty else {
            bootstrap = .failed("Missing API key for \(provider.name). Add it in Settings.")
            return
        }
        let config = BridgeInitializeConfig(
            provider: provider.provider,
            apiKey: apiKey,
            model: provider.model,
            baseUrl: provider.baseUrl,
            authMode: provider.provider == "anthropic" ? provider.authMode : nil,
            apiVersion: provider.provider == "anthropic" ? provider.apiVersion : nil,
            reasoningEffort: settings.defaultReasoning,
            thinkingVisible: settings.defaultThinkingVisible,
            permissionMode: settings.defaultPermissionMode,
            maxTurns: settings.maxTurns,
            maxTokens: settings.maxTokens
        )
        do {
            _ = try await bridge.initialize(config)
            bootstrap = .ready
            // Open every persisted project so the workspace is ready for resume.
            for project in projects {
                await openProjectInBridge(project)
            }
            await refreshModels()
        } catch {
            bootstrap = .failed("Initialize failed: \(error.localizedDescription)")
        }
    }

    func refreshModels() async {
        do {
            models = try await bridge.listModels()
        } catch {
            models = []
        }
    }

    func restartBridge() {
        bridge.runtime.terminate()
        bootstrap = .notStarted
        openedProjects.removeAll()
        initializationTask?.cancel()
        initializationTask = nil
        projectSelectionTask?.cancel()
        projectSelectionTask = nil
        newSessionTask?.cancel()
        newSessionTask = nil
        projectOpenTasks.values.forEach { $0.cancel() }
        projectOpenTasks.removeAll()
        projectRefreshTasks.values.forEach { $0.task.cancel() }
        projectRefreshTasks.removeAll()
        launchBridgeIfNeeded()
    }

    /// Re-initialize the bridge with the current default provider. Called after
    /// the user adds or changes the default provider in Settings so the running
    /// host picks up the new credentials without a full app restart.
    func reinitializeWithCurrentProvider() {
        if runtimeState != .running {
            restartBridge()
            return
        }
        initializationTask?.cancel()
        initializationTask = Task { [weak self] in
            await self?.initialize()
        }
    }

    // MARK: - Projects

    /// Runs an NSOpenPanel for choosing a workspace directory (design §5.1).
    func openProjectPanel() {
        let panel = NSOpenPanel()
        panel.canChooseDirectories = true
        panel.canChooseFiles = false
        panel.allowsMultipleSelection = false
        panel.prompt = "Open Project"
        if panel.runModal() == .OK, let url = panel.url {
            addProject(at: url)
        }
    }

    func addProject(at url: URL) {
        do {
            let bookmark = try url.bookmarkData(
                options: [.withSecurityScope],
                includingResourceValuesForKeys: nil,
                relativeTo: nil
            )
            _ = url.startAccessingSecurityScopedResource()
            let normalizedPath = url.standardizedFileURL.path

            // Re-selecting a project is also the recovery path for a stale
            // security-scoped bookmark. Refresh the existing entry instead of
            // creating a duplicate sidebar section, then relaunch the child so
            // it inherits the newly granted sandbox extension.
            if let index = projects.firstIndex(where: {
                URL(fileURLWithPath: $0.workspacePath).standardizedFileURL.path == normalizedPath
            }) {
                projects[index].name = url.lastPathComponent
                projects[index].workspacePath = normalizedPath
                projects[index].bookmarkData = bookmark
                projects[index].lastOpened = Date()
                let existing = projects[index]
                resolvedWorkspaceURLs[existing.id] = url
                selectedProjectId = existing.id
                Stores.saveProjects(projects)
                if bootstrap == .ready {
                    restartBridge()
                }
                return
            }

            let project = Project(
                name: url.lastPathComponent,
                workspacePath: normalizedPath,
                bookmarkData: bookmark,
                defaultProviderId: settings.defaultProviderId ?? defaultProvider?.id,
                defaultModel: defaultProvider?.model ?? "",
                defaultReasoning: settings.defaultReasoning,
                defaultThinkingVisible: settings.defaultThinkingVisible,
                defaultPermissionMode: settings.defaultPermissionMode
            )
            projects.append(project)
            Stores.saveProjects(projects)
            selectedProjectId = project.id
            sessionsByProject[project.id] = []
            resolvedWorkspaceURLs[project.id] = url
            if bootstrap == .ready {
                // A child can only inherit a security-scoped extension that is
                // active when Process.run() executes.
                restartBridge()
            }
        } catch {
            bootstrap = .failed("Could not bookmark project: \(error.localizedDescription)")
        }
    }

    func selectProject(_ id: String) {
        selectedProjectId = id
        selectedSessionId = nil
        guard bootstrap == .ready, let project = selectedProject else { return }
        projectSelectionTask?.cancel()
        projectSelectionTask = Task { [weak self] in
            guard let self else { return }
            // Do not scan a security-scoped Documents folder before its
            // bookmark is active. Opening and scanning are intentionally one
            // serialized operation to avoid File Provider deadlocks.
            if openedProjects.contains(id) {
                await self.refreshProjectIndexes(for: project)
            } else {
                await self.openProjectInBridge(project)
            }
        }
    }

    func removeProject(_ id: String) {
        projectRefreshTasks.removeValue(forKey: id)?.task.cancel()
        projects.removeAll(where: { $0.id == id })
        sessionsByProject.removeValue(forKey: id)
        workspaceFilesByProject.removeValue(forKey: id)
        workspaceFileIndexRevisions.removeValue(forKey: id)
        sessionIndexErrors.removeValue(forKey: id)
        workspaceFileIndexErrors.removeValue(forKey: id)
        openedProjects.remove(id)
        if selectedProjectId == id { selectedProjectId = projects.first?.id }
        Stores.saveProjects(projects)
    }

    func refreshProjectIndex(_ projectId: String) async {
        guard let project = projects.first(where: { $0.id == projectId }) else { return }
        if !openedProjects.contains(project.id) {
            await openProjectInBridge(project)
            return
        }
        await refreshProjectIndexes(for: project)
    }

    func requestProjectIndexRefresh(_ projectId: String) {
        projectRefreshTasks.removeValue(forKey: projectId)?.task.cancel()
        let generation = UUID()
        let task = Task(priority: .userInitiated) { [weak self] in
            guard let self else { return }
            await self.refreshProjectIndex(projectId)
            guard self.projectRefreshTasks[projectId]?.generation == generation else { return }
            self.projectRefreshTasks.removeValue(forKey: projectId)
        }
        projectRefreshTasks[projectId] = OwnedVoidTask(generation: generation, task: task)
    }

    private func refreshProjectIndexes(for project: Project) async {
        await refreshSessions(for: project)
        await refreshWorkspaceFiles(for: project)
    }

    private func refreshSessions(for project: Project) async {
        guard bootstrap == .ready, openedProjects.contains(project.id) else { return }
        do {
            let summaries = try await bridge.listSessions(projectId: project.id)
            let sessions = summaries.map { summary in
                SessionMeta(
                    id: summary.id,
                    projectId: project.id,
                    transcriptPath: summary.transcriptPath,
                    updatedAt: Self.bridgeDate(summary.updatedAt) ?? .distantPast,
                    title: summary.title
                )
            }
            for session in sessions {
                ensureSessionStatusModel(for: session.id, initial: session.stateHint)
            }
            guard projects.contains(where: { $0.id == project.id }) else { return }
            sessionsByProject[project.id] = applyOverrides(sessions)
            sessionIndexErrors.removeValue(forKey: project.id)
        } catch {
            // Keep the last good sidebar snapshot. Runtime diagnostics and the
            // local retry affordance expose the failure without taking the
            // model/session runtime offline.
            sessionIndexErrors[project.id] = error.localizedDescription
        }
    }

    private func refreshWorkspaceFiles(for project: Project) async {
        guard bootstrap == .ready, openedProjects.contains(project.id) else { return }
        do {
            let files = try await bridge.listWorkspaceFiles(projectId: project.id)
            guard projects.contains(where: { $0.id == project.id }) else { return }
            workspaceFilesByProject[project.id] = files
            workspaceFileIndexRevisions[project.id, default: 0] &+= 1
            workspaceFileIndexErrors.removeValue(forKey: project.id)
        } catch {
            // Keep the previous suggestions. Composer shows this error beside
            // a retry button rather than silently turning `@` into an empty UI.
            workspaceFileIndexErrors[project.id] = error.localizedDescription
        }
    }

    private static func bridgeDate(_ value: String) -> Date? {
        fractionalBridgeDateFormatter.date(from: value) ?? bridgeDateFormatter.date(from: value)
    }

    /// Merges Desktop-side overrides (custom title, archived, pinned) into the
    /// freshly scanned session list.
    private func applyOverrides(_ metas: [SessionMeta]) -> [SessionMeta] {
        metas.map { meta in
            var m = meta
            if let ov = sessionOverrides[m.id] {
                if let t = ov.customTitle, !t.isEmpty { m.title = t }
                m.archived = ov.archived
                m.pinned = ov.pinned
            }
            return m
        }
    }

    /// Resolves the security-scoped bookmark and tells the Bridge host to open
    /// the workspace so sessions can be created/resumed in it.
    func openProjectInBridge(_ project: Project) async {
        _ = await ensureProjectOpen(project)
    }

    private func ensureProjectOpen(_ project: Project) async -> Bool {
        if openedProjects.contains(project.id) { return true }
        if let existing = projectOpenTasks[project.id] {
            let outcome = await existing.value
            return applyProjectOpenOutcome(outcome, project: project)
        }

        let url: URL
        if let resolved = resolvedWorkspaceURLs[project.id] {
            url = resolved
        } else if let bookmark = project.bookmarkData {
            var stale = false
            if let resolved = try? URL(
                resolvingBookmarkData: bookmark,
                options: [.withSecurityScope],
                relativeTo: nil,
                bookmarkDataIsStale: &stale
            ) {
                _ = resolved.startAccessingSecurityScopedResource()
                resolvedWorkspaceURLs[project.id] = resolved
                url = resolved
            } else {
                url = URL(fileURLWithPath: project.workspacePath)
            }
        } else {
            url = URL(fileURLWithPath: project.workspacePath)
        }

        let bridge = self.bridge
        let projectId = project.id
        let workspacePath = url.path
        let openTask = Task(priority: .userInitiated) { () -> ProjectOpenOutcome in
            do {
                try await bridge.openProject(projectId: projectId, workspace: workspacePath)
                return .opened
            } catch {
                return .failed(error.localizedDescription)
            }
        }
        projectOpenTasks[project.id] = openTask
        let outcome = await openTask.value
        projectOpenTasks.removeValue(forKey: project.id)

        guard applyProjectOpenOutcome(outcome, project: project),
              projects.contains(where: { $0.id == project.id }) else {
            return false
        }
        if !openedProjects.contains(project.id) {
            openedProjects.insert(project.id)
            // Re-scan after the security-scoped bookmark is active. Direct
            // startup scans can be denied for Documents folders on a freshly
            // signed build even though the persisted bookmark is valid.
            await refreshProjectIndexes(for: project)
        }
        return true
    }

    private func applyProjectOpenOutcome(
        _ outcome: ProjectOpenOutcome,
        project: Project
    ) -> Bool {
        switch outcome {
        case .opened:
            return true
        case .failed(let detail):
            bootstrap = .failed("project.open failed for \(project.name): \(detail)")
            return false
        }
    }

    private func activateStoredProjectBookmarks() {
        for project in projects where resolvedWorkspaceURLs[project.id] == nil {
            guard let bookmark = project.bookmarkData else { continue }
            var stale = false
            guard let resolved = try? URL(
                resolvingBookmarkData: bookmark,
                options: [.withSecurityScope],
                relativeTo: nil,
                bookmarkDataIsStale: &stale
            ) else { continue }
            _ = resolved.startAccessingSecurityScopedResource()
            resolvedWorkspaceURLs[project.id] = resolved
        }
    }

    // MARK: - Sessions

    func requestNewSession() {
        guard newSessionTask == nil else { return }
        newSessionTask = Task(priority: .userInitiated) { [weak self] in
            guard let self else { return }
            await self.newSession()
            self.newSessionTask = nil
        }
    }

    func newSession() async {
        if selectedProjectId == nil {
            selectedProjectId = projects.first?.id
        }
        guard let project = selectedProject else { return }
        guard creatingSessionProjectId == nil else { return }
        creatingSessionProjectId = project.id
        defer { creatingSessionProjectId = nil }

        // The toolbar is intentionally available during startup. Serialize its
        // action behind bootstrap/project.open so an eager click cannot race the
        // Bridge and fail with not_initialized or unknown_project.
        guard await waitForBridgeReady() else { return }
        guard await ensureProjectOpen(project), bootstrap == .ready else { return }

        do {
            let result = try await bridge.createSession(projectId: project.id)
            let meta = SessionMeta(
                id: result.sessionId, projectId: project.id,
                transcriptPath: "", updatedAt: Date(), title: "New session"
            )
            ensureSessionStatusModel(for: meta.id, initial: meta.stateHint)
            sessionsByProject[project.id, default: []].insert(meta, at: 0)
            let vm = selectSession(result.sessionId, model: result.model, transcriptPath: nil)
            vm?.applyInitialQueue(result.queuedPrompts, paused: result.queuePaused)
            vm?.subscribe()
        } catch {
            bootstrap = .failed("session.create failed: \(error.localizedDescription)")
        }
    }

    func resumeSession(_ meta: SessionMeta) async {
        guard let project = projects.first(where: { $0.id == meta.projectId }) else { return }
        // A session can be clicked before its project is the active selection
        // (selectedProjectId is not persisted), so derive the project from the
        // session and make it active before wiring the view model.
        if selectedProjectId != project.id {
            selectedProjectId = project.id
        }
        let initialModel = project.defaultModel.isEmpty
            ? (defaultProvider?.model ?? "")
            : project.defaultModel
        // Show history from disk immediately, even if the bridge can't take over
        // (e.g. the session is open in the CLI - then it stays read-only here).
        let vm = selectSession(meta.id, model: initialModel, transcriptPath: meta.transcriptPath)
        await vm?.loadHistory()
        guard !Task.isCancelled else { return }
        vm?.subscribe()
        // Session rows are visible before provider initialization finishes. Do
        // not race `session.resume` against the Bridge `initialize` request.
        guard await waitForBridgeReady() else { return }
        guard !Task.isCancelled else { return }
        guard await ensureProjectOpen(project) else { return }
        do {
            let result = try await bridge.resumeSession(projectId: project.id, sessionId: meta.id)
            guard !Task.isCancelled else { return }
            if let resumed = sessionViewModels[meta.id] {
                resumed.selectedModel = result.model
                resumed.applyInitialQueue(result.queuedPrompts, paused: result.queuePaused)
            }
        } catch {
            // The bridge could not take over (e.g. session locked by the CLI, or
            // the host restarted). Surface a copyable error and mark the session
            // needs-attention so Send is disabled instead of failing with
            // "unknown session" on the next message.
            if let vm = sessionViewModels[meta.id] {
                vm.state = .needsAttention
                vm.lastError = error.localizedDescription
                vm.items.append(.make(.errorNotice(
                    "\(tr("Session not connected")): \(error.localizedDescription)"
                )))
            }
        }
    }

    /// Activates a sidebar selection and coordinates with an in-flight cache
    /// eviction. If `session.close` already left the process, wait for it and
    /// resume from disk exactly once instead of racing into an `in_use` error.
    func activateSession(_ meta: SessionMeta) async {
        if let eviction = sessionEvictions[meta.id] {
            if selectedSessionId == meta.id {
                selectedSessionVM = nil
            }
            let closed = await eviction.closeTask.value
            finishSessionEviction(
                id: meta.id,
                generation: eviction.generation,
                viewModel: eviction.viewModel,
                closed: closed
            )
            guard !Task.isCancelled else { return }
        }
        if let cached = sessionViewModels[meta.id] {
            selectedSessionId = meta.id
            selectedSessionVM = cached
            touchSession(meta.id)
            return
        }
        await resumeSession(meta)
    }

    /// Waits briefly for the app's one-time Bridge bootstrap while yielding the
    /// MainActor. A configuration failure returns immediately and remains
    /// visible through the existing bootstrap banner.
    private func waitForBridgeReady() async -> Bool {
        for _ in 0..<100 {
            if Task.isCancelled { return false }
            switch bootstrap {
            case .ready:
                return true
            case .failed:
                return false
            case .notStarted, .launching:
                try? await Task.sleep(for: .milliseconds(100))
            }
        }
        return bootstrap == .ready
    }

    @discardableResult
    func selectSession(_ id: String, model: String, transcriptPath: String?) -> SessionViewModel? {
        if sessionViewModels[id] == nil, let project = selectedProject {
            let pref = sessionPrefs[id]
            let vm = SessionViewModel(
                bridge: bridge,
                sessionId: id,
                projectId: project.id,
                model: model,
                reasoning: pref?.reasoning ?? settings.defaultReasoning,
                thinkingVisible: pref?.thinkingVisible ?? settings.defaultThinkingVisible,
                permissionMode: settings.defaultPermissionMode,
                statusModel: ensureSessionStatusModel(for: id),
                transcriptPath: transcriptPath
            )
            sessionViewModels[id] = vm
        }
        selectedSessionId = id
        selectedSessionVM = sessionViewModels[id]
        touchSession(id)
        trimSessionViewModelCacheIfNeeded()
        return sessionViewModels[id]
    }

    private func touchSession(_ id: String) {
        sessionAccessCounter &+= 1
        sessionLastAccess[id] = sessionAccessCounter
    }

    private func trimSessionViewModelCacheIfNeeded() {
        let excess = sessionViewModels.count - maximumCachedSessionViewModels
        guard excess > 0 else { return }
        let candidates = sessionViewModels
            .filter { id, vm in
                id != selectedSessionId
                    && sessionEvictions[id] == nil
                    && vm.isSafeToEvict
            }
            .sorted {
                sessionLastAccess[$0.key, default: 0]
                    < sessionLastAccess[$1.key, default: 0]
            }
        for (id, viewModel) in candidates.prefix(excess) {
            startSessionEviction(id: id, viewModel: viewModel)
        }
    }

    private func startSessionEviction(id: String, viewModel: SessionViewModel) {
        let generation = UUID()
        let bridge = self.bridge
        let closeTask = Task(priority: .utility) {
            do {
                try await bridge.closeSession(id)
                return true
            } catch {
                return false
            }
        }
        let eviction = SessionEviction(
            generation: generation,
            viewModel: viewModel,
            closeTask: closeTask
        )
        sessionEvictions[id] = eviction
        eviction.completionTask = Task { [weak self, eviction] in
            let closed = await closeTask.value
            self?.finishSessionEviction(
                id: id,
                generation: eviction.generation,
                viewModel: eviction.viewModel,
                closed: closed
            )
        }
    }

    private func finishSessionEviction(
        id: String,
        generation: UUID,
        viewModel: SessionViewModel,
        closed: Bool
    ) {
        guard sessionEvictions[id]?.generation == generation else { return }
        sessionEvictions.removeValue(forKey: id)
        guard closed, sessionViewModels[id] === viewModel else { return }
        viewModel.detach()
        sessionViewModels.removeValue(forKey: id)
        sessionLastAccess.removeValue(forKey: id)
        if selectedSessionId == id {
            selectedSessionVM = nil
        }
    }

    func sessionStatusModel(for id: String) -> SessionStatusModel? {
        sessionStatusModels[id]
    }

    @discardableResult
    private func ensureSessionStatusModel(
        for id: String,
        initial: BridgeProtocol.SessionState = .idle
    ) -> SessionStatusModel {
        if let existing = sessionStatusModels[id] { return existing }
        let status = SessionStatusModel(initial)
        sessionStatusModels[id] = status
        return status
    }

    // MARK: - Settings

    @discardableResult
    func addProvider(_ provider: ProviderConfig, apiKey: String) async -> Bool {
        guard await Keychain.set(apiKey, account: provider.keychainAccount) else {
            providerCredentialError = "Could not save the provider API key in macOS Keychain."
            return false
        }
        settings.providers.append(provider)
        let madeDefault = settings.defaultProviderId == nil
        if madeDefault { settings.defaultProviderId = provider.id }
        providerCredentialError = nil
        saveSettings()
        if madeDefault { reinitializeWithCurrentProvider() }
        return true
    }

    @discardableResult
    func updateProviderAPIKey(_ provider: ProviderConfig, apiKey: String) async -> Bool {
        guard await Keychain.set(apiKey, account: provider.keychainAccount) else {
            providerCredentialError = "Could not save the provider API key in macOS Keychain."
            return false
        }
        providerCredentialError = nil
        if settings.defaultProviderId == provider.id {
            reinitializeWithCurrentProvider()
        }
        return true
    }

    func deleteProvider(_ provider: ProviderConfig) async {
        guard await Keychain.delete(account: provider.keychainAccount) else {
            providerCredentialError = "Could not delete the provider API key from macOS Keychain."
            return
        }
        settings.providers.removeAll(where: { $0.id == provider.id })
        if settings.defaultProviderId == provider.id { settings.defaultProviderId = nil }
        providerCredentialError = nil
        saveSettings()
    }

    func saveSettings() {
        Stores.saveSettings(settings)
    }

    func showInspector(_ tab: InspectorTab? = nil) {
        if let tab { inspectorTab = tab }
        inspectorPresented = true
    }

    func requestFocus(_ target: AppFocusTarget) {
        focusTarget = target
        focusRequestID &+= 1
    }

    // MARK: - Session management (rename / archive / pin / delete)

    func renameSession(_ id: String, to title: String) {
        let trimmed = title.trimmingCharacters(in: .whitespacesAndNewlines)
        var ov = sessionOverrides[id] ?? SessionOverride()
        ov.customTitle = trimmed.isEmpty ? nil : trimmed
        sessionOverrides[id] = ov
        applyOverrideToSidebar(id)
        Stores.saveSessionOverrides(sessionOverrides)
    }

    func setArchived(_ id: String, archived: Bool) {
        var ov = sessionOverrides[id] ?? SessionOverride()
        ov.archived = archived
        sessionOverrides[id] = ov
        applyOverrideToSidebar(id)
        Stores.saveSessionOverrides(sessionOverrides)
    }

    func setPinned(_ id: String, pinned: Bool) {
        var ov = sessionOverrides[id] ?? SessionOverride()
        ov.pinned = pinned
        sessionOverrides[id] = ov
        applyOverrideToSidebar(id)
        Stores.saveSessionOverrides(sessionOverrides)
    }

    /// Mirrors an override change into the sidebar's in-memory `SessionMeta` so
    /// the row updates and re-sorts immediately, instead of round-tripping a
    /// full `session.list` + `project.files.list` per project over the Bridge.
    /// The override dict remains the source of truth and is re-applied on any
    /// future rescan via `applyOverrides`.
    private func applyOverrideToSidebar(_ id: String) {
        for (projectId, metas) in sessionsByProject {
            if let idx = metas.firstIndex(where: { $0.id == id }) {
                var m = metas[idx]
                if let ov = sessionOverrides[id] {
                    if let t = ov.customTitle, !t.isEmpty { m.title = t }
                    m.archived = ov.archived
                    m.pinned = ov.pinned
                }
                sessionsByProject[projectId]?[idx] = m
                break
            }
        }
    }

    /// Permanently delete a session.
    ///
    /// Performance contract (P0): the sidebar row is removed optimistically on
    /// the MainActor before this method returns, so the user sees immediate
    /// feedback. The Java Bridge then closes the host-side executor and journal
    /// before deleting the locked transcript off the UI actor. Persisted
    /// override/pref cleanup is deferred until after that succeeds. There is
    /// deliberately no full `refreshAllSessionIndexes` round
    /// trip - the row is gone the moment the user clicks, instead of waiting for
    /// every open project to be re-listed over the Bridge. On failure the row is
    /// restored and `sessionDeleteError` is surfaced.
    func deleteSession(_ id: String) {
        let signposter = DeletionMetrics.signposter
        let signpostID = signposter.makeSignpostID()
        let total = signposter.beginInterval("deletion.total", id: signpostID)
        sessionDeleteError = nil

        // 1. Optimistic UI removal (MainActor). The row is gone from
        //    `sessionsByProject` here; SwiftUI removes it on the next render.
        //    Overrides/prefs are intentionally left in place so the background
        //    task does not need to capture them across the actor boundary; they
        //    are removed only after the file delete succeeds.
        let uiRemoval = signposter.beginInterval("deletion.uiRemoval", id: signpostID)
        var removedMeta: SessionMeta?
        var removedProjectId: String?
        var replacementSelection: String?
        for (projectId, metas) in sessionsByProject {
            if let idx = metas.firstIndex(where: { $0.id == id }) {
                removedMeta = metas[idx]
                removedProjectId = projectId
                let ordered = Self.sidebarOrderedSessions(metas)
                let visibleIndex = ordered.firstIndex(where: { $0.id == id }) ?? 0
                let remainingOrdered = ordered.filter { $0.id != id }
                if !remainingOrdered.isEmpty {
                    replacementSelection = remainingOrdered[
                        min(visibleIndex, remainingOrdered.count - 1)
                    ].id
                }
                sessionsByProject[projectId]?.remove(at: idx)
                break
            }
        }
        let wasSelected = selectedSessionId == id
        if wasSelected { selectedSessionId = replacementSelection }
        let removedViewModel = sessionViewModels.removeValue(forKey: id)
        removedViewModel?.detach()
        signposter.endInterval("deletion.uiRemoval", uiRemoval)

        guard let meta = removedMeta, let projectId = removedProjectId else {
            // Session wasn't listed; nothing to roll back or clean up.
            signposter.endInterval("deletion.total", total)
            return
        }

        // 2. Bridge transaction: close/cancel the host-side session, release its
        //    file lock, and delete the transcript away from the SwiftUI actor.
        //    Keeping deletion in the persistence owner prevents an unlinked but
        //    still writable journal and makes external CLI locks fail safely.
        let bridge = self.bridge
        let pendingEviction = sessionEvictions.removeValue(forKey: id)
        deletionTasks[id]?.cancel()
        deletionTasks[id] = Task(priority: .utility) { [weak self] in
            defer {
                signposter.endInterval("deletion.total", total)
                self?.deletionTasks.removeValue(forKey: id)
            }
            await Task.yield()
            signposter.emitEvent("deletion.uiCommitOpportunity", id: signpostID)
            if let pendingEviction {
                pendingEviction.completionTask?.cancel()
                _ = await pendingEviction.closeTask.value
            }
            let bridgeDelete = signposter.beginInterval("deletion.bridgeDelete", id: signpostID)
            do {
                try await bridge.deleteSession(projectId: projectId, sessionId: id)
            } catch {
                signposter.endInterval("deletion.bridgeDelete", bridgeDelete)
                self?.restoreDeletedSession(
                    id: id, meta: meta, projectId: projectId,
                    viewModel: removedViewModel,
                    wasSelected: wasSelected, error: error.localizedDescription
                )
                await self?.reconnectRestoredSession(meta, viewModel: removedViewModel)
                return
            }
            signposter.endInterval("deletion.bridgeDelete", bridgeDelete)

            let storeSave = signposter.beginInterval("deletion.storeEnqueue", id: signpostID)
            self?.persistDeletedSessionRemoval(id: id)
            signposter.endInterval("deletion.storeEnqueue", storeSave)
        }
    }

    private static func sidebarOrderedSessions(_ sessions: [SessionMeta]) -> [SessionMeta] {
        let active = sessions.filter { !$0.archived }.sorted { lhs, rhs in
            if lhs.pinned != rhs.pinned { return lhs.pinned && !rhs.pinned }
            return lhs.updatedAt > rhs.updatedAt
        }
        let archived = sessions.filter(\.archived).sorted { $0.updatedAt > $1.updatedAt }
        return active + archived
    }

    /// Restores a session row (and its selection) after a failed delete so the
    /// UI matches the still-existing transcript on disk. Overrides/prefs were
    /// never removed, so they need no restoration.
    private func restoreDeletedSession(
        id: String, meta: SessionMeta, projectId: String,
        viewModel: SessionViewModel?, wasSelected: Bool, error: String
    ) {
        if var metas = sessionsByProject[projectId] {
            if !metas.contains(where: { $0.id == id }) {
                metas.append(meta)
                sessionsByProject[projectId] = metas
            }
        } else {
            sessionsByProject[projectId] = [meta]
        }
        if let viewModel {
            sessionViewModels[id] = viewModel
            viewModel.subscribe()
        }
        if wasSelected { selectedSessionId = id }
        sessionDeleteError = error
    }

    private func reconnectRestoredSession(_ meta: SessionMeta, viewModel: SessionViewModel?) async {
        guard let viewModel else { return }
        guard let project = projects.first(where: { $0.id == meta.projectId }) else { return }
        do {
            let result = try await bridge.resumeSession(projectId: project.id, sessionId: meta.id)
            viewModel.selectedModel = result.model
            viewModel.applyInitialQueue(result.queuedPrompts, paused: result.queuePaused)
            viewModel.subscribe()
        } catch {
            viewModel.state = .needsAttention
            viewModel.lastError = error.localizedDescription
        }
    }

    /// Removes and persists the override/pref entries for a session whose
    /// transcript was just deleted. MainActor so the write stays serialized with
    /// the other sidebar-mutation writers (rename/pin/archive).
    private func persistDeletedSessionRemoval(id: String) {
        sessionOverrides.removeValue(forKey: id)
        sessionPrefs.removeValue(forKey: id)
        sessionStatusModels.removeValue(forKey: id)
        sessionLastAccess.removeValue(forKey: id)
        Stores.saveSessionOverrides(sessionOverrides)
        Stores.saveSessionPrefs(sessionPrefs)
    }

    /// Localized string for the current UI language. Reads `settings.language`
    /// so views re-render automatically when the user switches language.
    func tr(_ key: String) -> String {
        L10n.tr(key, settings.language)
    }

    /// Set reasoning effort for the current session only and persist it per
    /// session (not as the global default), so other sessions keep their own
    /// value. New sessions still inherit the global default from Settings.
    func setReasoning(_ effort: String) {
        selectedSessionVM?.changeReasoning(effort)
        guard let id = selectedSessionId else { return }
        var pref = sessionPrefs[id] ?? SessionPref(
            reasoning: settings.defaultReasoning,
            thinkingVisible: settings.defaultThinkingVisible
        )
        pref.reasoning = effort
        sessionPrefs[id] = pref
        Stores.saveSessionPrefs(sessionPrefs)
    }

    /// Set the thinking-display toggle for the current session only and persist
    /// it per session.
    func setThinking(_ visible: Bool) {
        selectedSessionVM?.changeThinking(visible)
        guard let id = selectedSessionId else { return }
        var pref = sessionPrefs[id] ?? SessionPref(
            reasoning: settings.defaultReasoning,
            thinkingVisible: settings.defaultThinkingVisible
        )
        pref.thinkingVisible = visible
        sessionPrefs[id] = pref
        Stores.saveSessionPrefs(sessionPrefs)
    }

    func setPermissionMode(_ mode: String) {
        if let selectedSessionVM {
            selectedSessionVM.changePermissionMode(mode)
        } else {
            settings.defaultPermissionMode = mode
            saveSettings()
        }
    }

    nonisolated func trStatic(_ key: String, _ language: Language) -> String {
        L10n.tr(key, language)
    }
}
