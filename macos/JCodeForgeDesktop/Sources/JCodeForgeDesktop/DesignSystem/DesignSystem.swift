import SwiftUI
import BridgeClient

/// Shared visual language: status colors, chips, and card styling. Colors are
/// used only on icons, badges, and rules - never on large chat bubbles - and
/// every status is paired with an icon and text (design §6.3, §6.6).
enum DesignSystem {
    static func statusColor(_ state: BridgeProtocol.SessionState) -> Color {
        switch state {
        case .running: return .blue
        case .waitingApproval: return .orange
        case .completed: return .green
        case .needsAttention: return .red
        case .cancelled: return .secondary
        case .idle: return .secondary
        }
    }

    static func statusSymbol(_ state: BridgeProtocol.SessionState) -> String {
        switch state {
        case .running: return "circle.dotted"
        case .waitingApproval: return "hand.raised.fill"
        case .completed: return "checkmark.circle"
        case .needsAttention: return "exclamationmark.triangle"
        case .cancelled: return "stop.circle"
        case .idle: return "circle"
        }
    }

    /// English label (used as the localization key).
    static func statusLabel(_ state: BridgeProtocol.SessionState) -> String {
        switch state {
        case .running: return "Running"
        case .waitingApproval: return "Waiting approval"
        case .completed: return "Completed"
        case .needsAttention: return "Needs attention"
        case .cancelled: return "Cancelled"
        case .idle: return "Idle"
        }
    }

    static func riskSymbol(_ risk: BridgeProtocol.ToolRisk) -> String {
        switch risk {
        case .readOnly: return "doc.text.magnifyingglass"
        case .workspaceWrite: return "pencil"
        case .processExecution: return "terminal"
        }
    }

    static func riskColor(_ risk: BridgeProtocol.ToolRisk) -> Color {
        switch risk {
        case .readOnly: return .blue
        case .workspaceWrite: return .orange
        case .processExecution: return .red
        }
    }
}

/// A status chip with an icon + label + tinted ring, used in the sidebar and toolbar.
struct StatusChip: View {
    let state: BridgeProtocol.SessionState
    var compact: Bool = false
    @Environment(AppState.self) private var appState

    var body: some View {
        let label = appState.tr(DesignSystem.statusLabel(state))
        HStack(spacing: 4) {
            statusIcon
            if !compact {
                Text(label).font(.caption)
            }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 3)
        .background(DesignSystem.statusColor(state).opacity(0.12), in: Capsule())
        .overlay(Capsule().stroke(DesignSystem.statusColor(state).opacity(0.4)))
        .accessibilityElement(children: .combine)
        .accessibilityLabel(label)
    }

    @ViewBuilder
    private var statusIcon: some View {
        let icon = Image(systemName: DesignSystem.statusSymbol(state))
            .foregroundStyle(DesignSystem.statusColor(state))
        if state == .running {
            icon.symbolEffect(.variableColor.iterative, options: .repeating)
        } else {
            icon
        }
    }
}

/// Card container matching the design's 8-10pt corner radius and 10-12pt padding.
struct Card<Content: View>: View {
    let content: Content
    init(@ViewBuilder content: () -> Content) { self.content = content() }
    var body: some View {
        content
            .padding(11)
            .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 9))
            .overlay(RoundedRectangle(cornerRadius: 9).stroke(.separator))
    }
}
