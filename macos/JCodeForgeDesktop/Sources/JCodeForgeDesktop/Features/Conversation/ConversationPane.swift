import SwiftUI
import os.signpost
import BridgeClient
import ConversationCore

private let timelineInitialRenderLimit = 20
private let timelineRenderPageSize = 4
private let timelineAutoScrollInterval: TimeInterval = 0.10
private let timelineInitialRenderedByteBudget = 160 * 1_024
private let timelineMinimumVisibleRows = 4

private enum TimelineWindow {
    static func items(in items: [ConversationItem], renderLimit: Int) -> [ConversationItem] {
        let rowLimit = max(1, renderLimit)
        let additionalRows = max(0, rowLimit - timelineInitialRenderLimit)
        let byteBudget = timelineInitialRenderedByteBudget + additionalRows * 8 * 1_024
        var result: [ConversationItem] = []
        result.reserveCapacity(rowLimit)
        var renderedBytes = 0

        for item in items.reversed() where result.count < rowLimit {
            let nextBytes = item.presentationUTF8Count
            if result.count >= timelineMinimumVisibleRows,
               renderedBytes + nextBytes > byteBudget {
                break
            }
            result.append(item)
            renderedBytes += nextBytes
        }
        return Array(result.reversed())
    }
}

/// Center column: the conversation timeline plus the composer. Streams are
/// appended incrementally; the latest item is kept in view (design §5.3, §6.1).
struct ConversationPane: View {
    @Environment(AppState.self) private var state

    var body: some View {
        if let vm = state.selectedSessionVM {
            VStack(spacing: 0) {
                ConversationHeader(vm: vm)
                Divider()
                ConversationTimeline(vm: vm)
                Composer(vm: vm)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        } else {
            EmptyState(
                symbol: "hammer.circle",
                title: state.tr("Open a project to start building"),
                message: state.projects.isEmpty
                    ? state.tr("Use \u{201C}Open Folder\u{201D} to add a project workspace.")
                    : state.tr("Select a session or create a new one in the sidebar.")
            )
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
    }
}

private struct ConversationTimeline: View {
    @Bindable var vm: SessionViewModel

    var body: some View {
        if #available(macOS 15.0, *) {
            ModernConversationTimeline(vm: vm)
        } else {
            LegacyConversationTimeline(vm: vm)
        }
    }
}

private struct TimelineRows: View {
    @Environment(AppState.self) private var state
    @Bindable var vm: SessionViewModel
    let renderLimit: Int
    let loadEarlier: () -> Void
    static let bottomID = "conversation-bottom"

    private var displayedItems: [ConversationItem] {
        TimelineWindow.items(in: vm.items, renderLimit: renderLimit)
    }

    private var hiddenHistoryCount: Int {
        max(0, vm.items.count - displayedItems.count) + vm.earlierHistoryCount
    }

    var body: some View {
        // Keep the live SwiftUI tree to a small, explicitly paged window. A
        // LazyVStack is not safe for this workload: on macOS its lazy layout
        // engine can retain and copy an ever-growing height cache while the
        // last Markdown row changes and
        // ScrollViewReader keeps it anchored to the bottom. In a long stream
        // that feedback path grows to millions of LazyLayoutComputer nodes and
        // eventually beachballs the process. A bounded VStack has predictable
        // eager layout and avoids that private SwiftUI cache entirely.
        VStack(alignment: .leading, spacing: 14) {
            if hiddenHistoryCount > 0 {
                Button(action: loadEarlier) {
                    Label(
                        "\(state.tr("Load earlier")) (\(hiddenHistoryCount))",
                        systemImage: "clock.arrow.circlepath"
                    )
                    .font(.caption)
                }
                .buttonStyle(.borderless)
                .frame(maxWidth: .infinity)
            }
            if vm.items.isEmpty {
                EmptyConversation()
                    .padding(.top, 40)
            }
            ForEach(displayedItems) { item in
                ConversationItemView(item: item, vm: vm)
                    .id(item.id)
            }
            Color.clear.frame(height: 1).id(Self.bottomID)
        }
        .padding(16)
    }
}

private struct ConversationSelectionPolicy: ViewModifier {
    let enabled: Bool

    @ViewBuilder
    func body(content: Content) -> some View {
        if enabled {
            content.textSelection(.enabled)
        } else {
            content.textSelection(.disabled)
        }
    }
}

@available(macOS 15.0, *)
private struct ModernConversationTimeline: View {
    @Environment(AppState.self) private var state
    @Bindable var vm: SessionViewModel
    @State private var followOutput = true
    @State private var isNearBottom = true
    @State private var isUserScrolling = false
    @State private var unreadSnapshots = 0
    @State private var pendingHistoryAnchor: UUID?
    @State private var renderLimit = timelineInitialRenderLimit
    @State private var lastAutoScrollAt: TimeInterval = 0
    @State private var lastNearBottomDistance: CGFloat = .infinity

    var body: some View {
        ScrollViewReader { proxy in
            ZStack(alignment: .bottomTrailing) {
                ScrollView {
                    TimelineRows(vm: vm, renderLimit: renderLimit) {
                        revealEarlierHistory()
                    }
                }
                .onScrollGeometryChange(for: CGFloat.self) { geometry in
                    geometry.contentSize.height - geometry.visibleRect.maxY
                } action: { _, distance in
                    // Debounce geometry callbacks: tiny layout jitter around
                    // the 120pt threshold would otherwise flip the @State on
                    // every callback and re-invalidate the timeline each frame
                    // (the layout-storm loop measured at ~98% CPU streaming).
                    // Only act when the bottom distance actually moved by more
                    // than 10pt, or while the user is dragging/decaying.
                    let nearBottom = distance < 120
                    guard isUserScrolling || abs(distance - lastNearBottomDistance) > 10 else {
                        return
                    }
                    lastNearBottomDistance = distance
                    isNearBottom = nearBottom
                    if nearBottom {
                        followOutput = true
                        unreadSnapshots = 0
                    } else if isUserScrolling {
                        followOutput = false
                    }
                }
                .onScrollPhaseChange { _, phase in
                    isUserScrolling = phase == .tracking
                        || phase == .interacting
                        || phase == .decelerating
                }
                .onChange(of: vm.streamRevision) { _, _ in
                    if followOutput {
                        let now = ProcessInfo.processInfo.systemUptime
                        guard now - lastAutoScrollAt >= timelineAutoScrollInterval else {
                            return
                        }
                        lastAutoScrollAt = now
                        StreamingMetrics.signposter.emitEvent("streaming.autoScroll")
                        scrollToBottom(proxy, animated: false)
                    } else {
                        unreadSnapshots += 1
                    }
                }
                .onChange(of: vm.items.last?.id) { _, _ in
                    guard let last = vm.items.last else { return }
                    if case .user = last.kind {
                        renderLimit = timelineInitialRenderLimit
                        followOutput = true
                        unreadSnapshots = 0
                    }
                    if followOutput { scrollToBottom(proxy, animated: false) }
                }
                .onChange(of: vm.items.first?.id) { _, _ in
                    guard let anchor = pendingHistoryAnchor else { return }
                    proxy.scrollTo(anchor, anchor: .top)
                    pendingHistoryAnchor = nil
                }
                .onChange(of: renderLimit) { _, _ in
                    restorePendingHistoryAnchor(proxy)
                }
                .onChange(of: vm.isRunning) { _, isRunning in
                    guard !isRunning, followOutput else { return }
                    lastAutoScrollAt = ProcessInfo.processInfo.systemUptime
                    scrollToBottom(proxy, animated: false)
                }

                if !followOutput || !isNearBottom {
                    Button {
                        followOutput = true
                        unreadSnapshots = 0
                        scrollToBottom(proxy, animated: true)
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "arrow.down")
                            Text(unreadSnapshots > 0
                                 ? "\(state.tr("Jump to latest")) (\(unreadSnapshots))"
                                 : state.tr("Jump to latest"))
                        }
                        .font(.caption)
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                    .padding(14)
                }
            }
        }
    }

    private func revealEarlierHistory() {
        followOutput = false
        pendingHistoryAnchor = TimelineWindow.items(
            in: vm.items,
            renderLimit: renderLimit
        ).first?.id

        if vm.items.count > renderLimit {
            renderLimit = min(vm.items.count, renderLimit + timelineRenderPageSize)
        } else {
            _ = vm.loadEarlierHistory()
            renderLimit += timelineRenderPageSize
        }
    }

    private func restorePendingHistoryAnchor(_ proxy: ScrollViewProxy) {
        guard let anchor = pendingHistoryAnchor else { return }
        proxy.scrollTo(anchor, anchor: .top)
        pendingHistoryAnchor = nil
    }

    private func scrollToBottom(_ proxy: ScrollViewProxy, animated: Bool) {
        if animated {
            withAnimation(.easeOut(duration: 0.18)) {
                proxy.scrollTo(TimelineRows.bottomID, anchor: .bottom)
            }
        } else {
            var transaction = Transaction()
            transaction.disablesAnimations = true
            withTransaction(transaction) {
                proxy.scrollTo(TimelineRows.bottomID, anchor: .bottom)
            }
        }
    }
}

/// macOS 14 lacks scroll phase/geometry APIs. It keeps the same bounded update
/// cadence and offers an explicit resume button after a drag gesture.
private struct LegacyConversationTimeline: View {
    @Environment(AppState.self) private var state
    @Bindable var vm: SessionViewModel
    @State private var followOutput = true
    @State private var unreadSnapshots = 0
    @State private var pendingHistoryAnchor: UUID?
    @State private var renderLimit = timelineInitialRenderLimit
    @State private var lastAutoScrollAt: TimeInterval = 0

    var body: some View {
        ScrollViewReader { proxy in
            ZStack(alignment: .bottomTrailing) {
                ScrollView {
                    TimelineRows(vm: vm, renderLimit: renderLimit) {
                        revealEarlierHistory()
                    }
                }
                .simultaneousGesture(DragGesture(minimumDistance: 2).onChanged { _ in
                    followOutput = false
                })
                .onChange(of: vm.streamRevision) { _, _ in
                    if followOutput {
                        let now = ProcessInfo.processInfo.systemUptime
                        guard now - lastAutoScrollAt >= timelineAutoScrollInterval else {
                            return
                        }
                        lastAutoScrollAt = now
                        StreamingMetrics.signposter.emitEvent("streaming.autoScroll")
                        proxy.scrollTo(TimelineRows.bottomID, anchor: .bottom)
                    } else {
                        unreadSnapshots += 1
                    }
                }
                .onChange(of: vm.items.last?.id) { _, last in
                    guard let last else { return }
                    if case .user = vm.items.last?.kind {
                        renderLimit = timelineInitialRenderLimit
                        followOutput = true
                        unreadSnapshots = 0
                    }
                    if followOutput { proxy.scrollTo(last, anchor: .bottom) }
                }
                .onChange(of: vm.items.first?.id) { _, _ in
                    guard let anchor = pendingHistoryAnchor else { return }
                    proxy.scrollTo(anchor, anchor: .top)
                    pendingHistoryAnchor = nil
                }
                .onChange(of: renderLimit) { _, _ in
                    restorePendingHistoryAnchor(proxy)
                }
                .onChange(of: vm.isRunning) { _, isRunning in
                    guard !isRunning, followOutput else { return }
                    lastAutoScrollAt = ProcessInfo.processInfo.systemUptime
                    proxy.scrollTo(TimelineRows.bottomID, anchor: .bottom)
                }

                if !followOutput {
                    Button {
                        followOutput = true
                        unreadSnapshots = 0
                        withAnimation(.easeOut(duration: 0.18)) {
                            proxy.scrollTo(TimelineRows.bottomID, anchor: .bottom)
                        }
                    } label: {
                        Label(state.tr("Jump to latest"), systemImage: "arrow.down")
                            .font(.caption)
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                    .padding(14)
                }
            }
        }
    }

    private func revealEarlierHistory() {
        followOutput = false
        pendingHistoryAnchor = TimelineWindow.items(
            in: vm.items,
            renderLimit: renderLimit
        ).first?.id

        if vm.items.count > renderLimit {
            renderLimit = min(vm.items.count, renderLimit + timelineRenderPageSize)
        } else {
            _ = vm.loadEarlierHistory()
            renderLimit += timelineRenderPageSize
        }
    }

    private func restorePendingHistoryAnchor(_ proxy: ScrollViewProxy) {
        guard let anchor = pendingHistoryAnchor else { return }
        proxy.scrollTo(anchor, anchor: .top)
        pendingHistoryAnchor = nil
    }
}

private struct ConversationHeader: View {
    @Environment(AppState.self) private var state
    let vm: SessionViewModel
    var body: some View {
        HStack(spacing: 10) {
            StatusChip(state: vm.state)
            Text(vm.sessionId).font(.caption).foregroundStyle(.secondary).lineLimit(1)
            Spacer()
            if !vm.usageText.isEmpty {
                Text(vm.usageText).font(.caption).foregroundStyle(.secondary)
            }
            if vm.thinkingVisible {
                Label(state.tr("Thinking"), systemImage: "brain").font(.caption).foregroundStyle(.purple)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 8)
    }
}

private struct EmptyConversation: View {
    @Environment(AppState.self) private var state
    var body: some View {
        VStack(spacing: 12) {
            Text(state.tr("Ask JCodeForge"))
                .font(.title2)
                .foregroundStyle(.secondary)
            Text(state.tr("Describe a task, then approve tool calls as they arrive."))
                .font(.callout)
                .foregroundStyle(.tertiary)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
    }
}

struct ConversationItemView: View {
    @Environment(AppState.self) private var state
    let item: ConversationItem
    @Bindable var vm: SessionViewModel

    var body: some View {
        Group {
            switch item.kind {
            case .user(let text):
                HStack {
                    Spacer(minLength: 40)
                    Text(text)
                        .padding(10)
                        .background(Color.accentColor.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
                        .frame(maxWidth: 460, alignment: .trailing)
                        .textSelection(.enabled)
                }
                .accessibilityLabel(state.tr("You") + ": \(text)")
            case .assistant(let document):
                AssistantMessageView(document: document, fontSize: state.settings.fontSize)
                    .accessibilityElement(children: .contain)
            case .thinking(let document):
                ThinkingDisclosure(document: document)
            case .tool(let toolState):
                ToolCard(toolState: toolState)
            case .permission(let payload, let resolved):
                PermissionCard(payload: payload, resolved: resolved) { response in
                    vm.respond(permissionId: payload.permissionId, response)
                }
            case .systemNotice(let text):
                Label(text, systemImage: "info.circle")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            case .errorNotice(let text):
                ErrorNoticeView(text: text)
            }
        }
        .contextMenu { contextMenuItems }
    }

    @ViewBuilder
    private var contextMenuItems: some View {
        let selection = Self.selectedTextFromFirstResponder()
        if let selection, !selection.isEmpty {
            Button {
                vm.quoteReply(selection)
                state.requestFocus(.conversation)
            } label: {
                Label(state.tr("Reply to selection"), systemImage: "arrow.uturn.left.circle")
            }
            Button {
                NSPasteboard.general.clearContents()
                NSPasteboard.general.setString(selection, forType: .string)
            } label: {
                Label(state.tr("Copy"), systemImage: "doc.on.doc")
            }
            Divider()
        }
        Button {
            copyMessageText()
        } label: {
            Label(state.tr("Copy"), systemImage: "doc.on.doc")
        }
    }

    /// Reads the currently selected text from the first responder. SwiftUI's
    /// text-selection overlay is an NSTextView; when the user drags a selection
    /// it becomes the first responder, so a right-click can grab its range.
    private static func selectedTextFromFirstResponder() -> String? {
        guard let editor = NSApp.keyWindow?.firstResponder as? NSTextView else {
            return nil
        }
        let range = editor.selectedRange()
        guard range.location != NSNotFound, range.length > 0,
              range.location + range.length <= editor.string.utf16.count else {
            return nil
        }
        return (editor.string as NSString).substring(with: range)
    }

    private func copyMessageText() {
        let text: String
        switch item.kind {
        case .user(let t), .systemNotice(let t), .errorNotice(let t):
            text = t
        case .assistant(let document):
            text = document.rawText
        case .thinking(let document):
            text = document.rawText
        case .tool(let toolState):
            text = toolState.started.description
        case .permission(let payload, _):
            text = payload.description
        }
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
    }
}

/// Completed Markdown regions retain stable identities; only the inexpensive
/// live tail is replaced during streaming.
private struct AssistantMessageView: View {
    let document: StreamingMarkdownDocument
    let fontSize: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            // The stable segments are isolated behind an Equatable view so that
            // while only the tail grows, SwiftUI skips re-evaluating this body
            // and therefore does not re-initialize the MarkdownView children
            // (whose init would otherwise re-parse their source every ~32ms).
            StableMarkdownSegments(segments: document.segments, fontSize: fontSize)
                .equatable()
                // Scope SwiftUI's AppKit selection overlay to one immutable
                // response. Applying it to the entire timeline makes an input
                // edit invalidate selection geometry for every historical row.
                .modifier(ConversationSelectionPolicy(enabled: !document.isStreaming))
            if !document.tail.isEmpty {
                LiveMarkdownTail(document: document, fontSize: fontSize)
                    // A promoted prefix moves from the live renderer into the
                    // immutable stack. Reset the live view so it cannot briefly
                    // repeat the old prefix while the new tail is being parsed.
                    .id(document.segments.count)
            }
        }
        .frame(maxWidth: 760, alignment: .leading)
    }
}

/// Renders the completed, immutable Markdown segments. Equatable so SwiftUI
/// skips re-evaluating the body (and re-initializing its MarkdownView children,
/// which would re-parse their source) while only the streaming tail changes.
/// This is the targeted fix for "streaming gets slower as the reply grows":
/// each stable segment is parsed exactly once.
private struct StableMarkdownSegments: View, Equatable, Sendable {
    let segments: [MarkdownSegment]
    let fontSize: CGFloat

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            ForEach(segments) { segment in
                MarkdownView(sourceID: segment.id, text: segment.source, fontSize: fontSize)
            }
        }
    }

    /// Segments are append-only (promotion / final commit never mutate an
    /// existing segment), so identity is fully determined by count plus the
    /// first/last segment IDs — no O(total text) string comparison per flush.
    nonisolated static func == (lhs: Self, rhs: Self) -> Bool {
        guard lhs.fontSize == rhs.fontSize,
              lhs.segments.count == rhs.segments.count else {
            return false
        }
        return lhs.segments.first?.id == rhs.segments.first?.id
            && lhs.segments.last?.id == rhs.segments.last?.id
    }
}

private struct LiveMarkdownTail: View {
    let document: StreamingMarkdownDocument
    let fontSize: CGFloat

    var body: some View {
        Group {
            if document.tailHasOpenFence {
                VStack(alignment: .leading, spacing: 5) {
                    if let language = document.tailFenceLanguage {
                        Text(language)
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    }
                    NativeStreamingTextView(
                        source: document.tail,
                        sourceRevision: document.revision,
                        latestDelta: document.latestDelta,
                        visibleContentStartUTF8Offset: document.liveTailContentUTF8Offset,
                        fontSize: fontSize,
                        style: .code
                    )
                    .frame(maxWidth: 760, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
                }
                .padding(10)
                .background {
                    RoundedRectangle(cornerRadius: 8).fill(Color.secondary.opacity(0.08))
                }
            } else {
                // Keep the continuously-mutated region in one TextKit storage.
                // The source is presentation-sanitized so incomplete or
                // CJK-adjacent Markdown delimiters never leak into the UI.
                NativeStreamingTextView(
                    source: document.tail,
                    sourceRevision: document.revision,
                    latestDelta: document.latestDelta,
                    fontSize: fontSize,
                    style: .prose
                )
                    .frame(maxWidth: 760, alignment: .leading)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityLabel("JCodeForge response in progress")
    }
}

/// Copyable error notice: selectable text + a copy button so the user can
/// paste the full error into a bug report.
struct ErrorNoticeView: View {
    @Environment(AppState.self) private var state
    let text: String

    var body: some View {
        HStack(alignment: .top, spacing: 6) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(.red)
                .font(.callout)
            VStack(alignment: .leading, spacing: 4) {
                Text(text)
                    .font(.callout)
                    .foregroundStyle(.red)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(text, forType: .string)
                } label: {
                    Label(state.tr("Copy"), systemImage: "doc.on.doc")
                        .font(.caption2)
                }
                .buttonStyle(.borderless)
            }
        }
        .padding(8)
        .background(Color.red.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
    }
}

private struct ThinkingDisclosure: View {
    @Environment(AppState.self) private var state
    let document: StreamingTextDocument
    @State private var expanded = false
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Button {
                withAnimation(.easeInOut(duration: 0.15)) { expanded.toggle() }
            } label: {
                HStack(spacing: 5) {
                    Image(systemName: expanded ? "chevron.down" : "chevron.right")
                        .font(.caption2)
                        .frame(width: 10)
                    Label(state.tr("Thinking"), systemImage: "brain.head.profile")
                        .font(.caption)
                    if document.isStreaming {
                        // Static indicator: an indeterminate ProgressView
                        // animates every frame; while a long reasoning stream
                        // is visible that animation drives a CA transaction +
                        // window layout per frame (measured layout-storm
                        // source at ~98% CPU while streaming).
                        Image(systemName: "ellipsis")
                            .font(.caption2)
                            .accessibilityLabel(state.tr("Thinking\u{2026}"))
                    }
                    Spacer(minLength: 0)
                }
                .foregroundStyle(.purple)
                .padding(.vertical, 4)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            if expanded {
                VStack(alignment: .leading, spacing: 0) {
                    ForEach(document.segments) { segment in
                        Text(segment.text)
                    }
                    if !document.tail.isEmpty {
                        // The mutable tail renders through the TextKit
                        // incremental path (plain style: raw text, no markdown
                        // sanitizing) so a long reasoning stream appends in
                        // place instead of rebuilding SwiftUI Text each flush.
                        NativeStreamingTextView(
                            source: document.tail,
                            sourceRevision: document.revision,
                            latestDelta: document.latestDelta,
                            fontSize: 11,
                            style: .plain
                        )
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                .modifier(ConversationSelectionPolicy(enabled: !document.isStreaming))
            }
        }
        .padding(8)
        .background(Color.purple.opacity(0.06), in: RoundedRectangle(cornerRadius: 8))
    }
}

struct EmptyState: View {
    @Environment(AppState.self) private var state
    let symbol: String
    let title: String
    let message: String
    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: symbol).font(.system(size: 48)).foregroundStyle(.tint)
            Text(title).font(.title2)
            Text(message).font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
        }
        .padding()
    }
}
