import SwiftUI
import BridgeClient

/// Inline permission card. Three explicit choices - Allow once / Always allow
/// this tool (session) / Deny once - with the full command and working directory
/// shown for risky calls (design §5.5). Resolved cards show the outcome.
struct PermissionCard: View {
    @Environment(AppState.self) private var state
    let payload: PermissionRequestedPayload
    let resolved: BridgeProtocol.PermissionResponse?
    let onRespond: (BridgeProtocol.PermissionResponse) -> Void

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 8) {
                    Image(systemName: "hand.raised.fill")
                        .foregroundStyle(.orange)
                    Text(String(format: state.tr("%@ permission required"), payload.toolName))
                        .font(.headline)
                    Spacer()
                    if let resolved {
                        Text(state.tr(resolved == .denyOnce ? "Deny once" : "Allow once"))
                            .font(.caption)
                            .padding(.horizontal, 8).padding(.vertical, 2)
                            .background(resolved == .denyOnce ? Color.red.opacity(0.15) : Color.green.opacity(0.15), in: Capsule())
                    }
                }
                Text(payload.description)
                    .font(.system(.callout, design: .monospaced))
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(8)
                    .background(.quaternary.opacity(0.6), in: RoundedRectangle(cornerRadius: 6))
                if let workingDirectory = payload.workingDirectory {
                    Label(workingDirectory, systemImage: "folder")
                        .font(.caption2).foregroundStyle(.secondary).lineLimit(1)
                }
                if resolved == nil {
                    HStack(spacing: 8) {
                        Button(state.tr("Allow once")) { onRespond(.allowOnce) }
                            .buttonStyle(.borderedProminent)
                        Button(state.tr("Always allow this tool")) { onRespond(.allowForSession) }
                            .buttonStyle(.bordered)
                        Button(state.tr("Deny once"), role: .destructive) { onRespond(.denyOnce) }
                            .buttonStyle(.bordered)
                        Spacer()
                    }
                    .padding(.top, 2)
                }
            }
        }
        .overlay(RoundedRectangle(cornerRadius: 9).stroke(.orange.opacity(0.5), lineWidth: 1.5))
        .accessibilityElement(children: .combine)
        .accessibilityLabel(String(format: state.tr("%@ permission required"), payload.toolName))
    }
}
