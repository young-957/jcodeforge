import SwiftUI
import os.signpost
import BridgeClient
import ConversationCore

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
    let loadEarlier: () -> Void
    static let bottomID = "conversation-bottom"

    var body: some View {
        LazyVStack(alignment: .leading, spacing: 14) {
            if vm.hasEarlierHistory {
                Button(action: loadEarlier) {
                    Label(
                        "\(state.tr("Load earlier")) (\(vm.earlierHistoryCount))",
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
            ForEach(vm.items) { item in
                ConversationItemView(item: item, vm: vm)
                    .id(item.id)
            }
            Color.clear.frame(height: 1).id(Self.bottomID)
        }
        .padding(16)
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

    var body: some View {
        ScrollViewReader { proxy in
            ZStack(alignment: .bottomTrailing) {
                ScrollView {
                    TimelineRows(vm: vm) {
                        followOutput = false
                        pendingHistoryAnchor = vm.loadEarlierHistory()
                    }
                }
                .onScrollGeometryChange(for: Bool.self) { geometry in
                    geometry.contentSize.height - geometry.visibleRect.maxY < 120
                } action: { _, nearBottom in
                    isNearBottom = nearBottom
                    if nearBottom {
                        followOutput = true
                        unreadSnapshots = 0
                    } else if isUserScrolling {
                        followOutput = false
                    } else if followOutput {
                        // Markdown/code blocks can finish layout after the item
                        // ID changes. Re-anchor once more while follow mode is
                        // still active instead of leaving a newly opened long
                        // transcript halfway down the page.
                        DispatchQueue.main.async {
                            scrollToBottom(proxy, animated: false)
                        }
                    }
                }
                .onScrollPhaseChange { _, phase in
                    isUserScrolling = phase == .tracking
                        || phase == .interacting
                        || phase == .decelerating
                }
                .onChange(of: vm.streamRevision) { _, _ in
                    if followOutput {
                        StreamingMetrics.signposter.emitEvent("streaming.autoScroll")
                        scrollToBottom(proxy, animated: false)
                    } else {
                        unreadSnapshots += 1
                    }
                }
                .onChange(of: vm.items.last?.id) { _, _ in
                    guard let last = vm.items.last else { return }
                    if case .user = last.kind {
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

    var body: some View {
        ScrollViewReader { proxy in
            ZStack(alignment: .bottomTrailing) {
                ScrollView {
                    TimelineRows(vm: vm) {
                        followOutput = false
                        pendingHistoryAnchor = vm.loadEarlierHistory()
                    }
                }
                .simultaneousGesture(DragGesture(minimumDistance: 2).onChanged { _ in
                    followOutput = false
                })
                .onChange(of: vm.streamRevision) { _, _ in
                    if followOutput {
                        StreamingMetrics.signposter.emitEvent("streaming.autoScroll")
                        proxy.scrollTo(TimelineRows.bottomID, anchor: .bottom)
                    } else {
                        unreadSnapshots += 1
                    }
                }
                .onChange(of: vm.items.last?.id) { _, last in
                    guard let last else { return }
                    if case .user = vm.items.last?.kind {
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
        switch item.kind {
        case .user(let text):
            HStack {
                Spacer(minLength: 40)
                Text(text)
                    .padding(10)
                    .background(Color.accentColor.opacity(0.12), in: RoundedRectangle(cornerRadius: 12))
                    .frame(maxWidth: 460, alignment: .trailing)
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

    nonisolated static func == (lhs: Self, rhs: Self) -> Bool {
        lhs.segments == rhs.segments && lhs.fontSize == rhs.fontSize
    }
}

private struct LiveMarkdownTail: View {
    let document: StreamingMarkdownDocument
    let fontSize: CGFloat
    @State private var sourceID = UUID()

    var body: some View {
        Group {
            if document.tailHasOpenFence {
                VStack(alignment: .leading, spacing: 5) {
                    if let language = document.tailFenceLanguage {
                        Text(language)
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    }
                    Text(document.liveTailText)
                        .font(.system(size: fontSize - 1, design: .monospaced))
                        .lineSpacing(fontSize * 0.34)
                        .frame(maxWidth: 760, alignment: .leading)
                        .textSelection(.enabled)
                }
                .padding(10)
                .background {
                    RoundedRectangle(cornerRadius: 8).fill(Color.secondary.opacity(0.08))
                }
            } else {
                // Only this bounded mutable tail is reparsed during streaming;
                // completed segments above retain stable views and cached ASTs.
                MarkdownView(
                    sourceID: sourceID,
                    sourceVersion: document.revision,
                    text: document.liveTailText,
                    fontSize: fontSize
                )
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
                    .textSelection(.enabled)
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
                        ProgressView().controlSize(.mini)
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
                        Text(document.tail)
                    }
                }
                .font(.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, alignment: .leading)
                .textSelection(.enabled)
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
