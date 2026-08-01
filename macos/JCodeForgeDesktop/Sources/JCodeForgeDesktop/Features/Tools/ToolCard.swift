import SwiftUI
import BridgeClient

/// A compact, de-emphasized tool-call row - one per call, transitioning from
/// running to completed. Small secondary text keeps the tool call as a subtle
/// supplement to the conversation flow instead of a full-width block. Click to
/// expand and see arguments/output. The collapsed row is interactive: copy the
/// output or expand without leaving the conversation.
struct ToolCard: View {
    @Environment(AppState.self) private var state
    let toolState: ToolCallState
    @State private var expanded = false

    private var started: ToolStartedPayload { toolState.started }
    private var completed: ToolCompletedPayload? { toolState.completed }
    private var risk: BridgeProtocol.ToolRisk { ToolCard.risk(forName: started.name) }

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            Rectangle()
                .fill(DesignSystem.riskColor(risk).opacity(0.55))
                .frame(width: 2.5)
            VStack(alignment: .leading, spacing: 4) {
                HStack(spacing: 6) {
                    Image(systemName: DesignSystem.riskSymbol(risk))
                        .foregroundStyle(DesignSystem.riskColor(risk))
                        .font(.caption2)
                    Text(started.name)
                        .font(.caption)
                        .fontWeight(.medium)
                        .foregroundStyle(.secondary)
                    Text("·")
                        .font(.caption2)
                        .foregroundStyle(.tertiary)
                    Text(started.description)
                        .font(.caption2)
                        .foregroundStyle(.secondary)
                        .lineLimit(expanded ? nil : 1)
                    Spacer(minLength: 4)
                    if let completed {
                        Text("\(completed.durationMs) ms")
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                        Image(systemName: completed.success ? "checkmark.circle.fill" : "xmark.circle.fill")
                            .foregroundStyle(completed.success ? .green : .red)
                            .font(.caption2)
                    } else {
                        // Static while running: an indeterminate spinner
                        // animates every frame, keeping the window layout
                        // busy for the whole tool duration.
                        Image(systemName: "gearshape.2.fill")
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    }
                    Button { expanded.toggle() } label: {
                        Image(systemName: expanded ? "chevron.down" : "chevron.right")
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                    }
                    .buttonStyle(.plain)
                    .help(expandHelp)
                }
                if expanded {
                    Divider()
                    if !started.input.isEmpty {
                        HStack {
                            Text(state.tr("Arguments"))
                                .font(.caption2).foregroundStyle(.tertiary)
                            Spacer()
                            Button(state.tr("Copy arguments")) {
                                NSPasteboard.general.clearContents()
                                NSPasteboard.general.setString(pretty(started.input), forType: .string)
                            }
                            .buttonStyle(.borderless)
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                        }
                        Text(pretty(started.input))
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(6)
                            .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 5))
                            .textSelection(.enabled)
                    }
                    if let completed, !completed.output.isEmpty {
                        HStack {
                            Text(state.tr("Output"))
                                .font(.caption2).foregroundStyle(.tertiary)
                            Spacer()
                            Button(state.tr("Copy output")) {
                                NSPasteboard.general.clearContents()
                                NSPasteboard.general.setString(completed.output, forType: .string)
                            }
                            .buttonStyle(.borderless)
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                        }
                        ScrollView(.horizontal, showsIndicators: false) {
                            Text(completed.output)
                                .font(.system(size: 11, design: .monospaced))
                                .foregroundStyle(.secondary)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .padding(6)
                                .background(.quaternary.opacity(0.5), in: RoundedRectangle(cornerRadius: 5))
                                .textSelection(.enabled)
                        }
                        if completed.truncated {
                            Text(state.tr("Output") + "…")
                                .font(.caption2).foregroundStyle(.tertiary)
                        }
                    }
                }
            }
        }
        .padding(.vertical, 2)
        .padding(.horizontal, 4)
        .contentShape(Rectangle())
        .onTapGesture { expanded.toggle() }
        .accessibilityElement(children: .combine)
        .accessibilityLabel(accessibilityLabel)
    }

    private var expandHelp: String {
        completed == nil ? started.name : String(format: state.tr("%@ completed"), started.name)
    }
    private var accessibilityLabel: String {
        if let completed {
            return String(format: state.tr("%@ completed"), started.name) + ", \(completed.durationMs) ms"
        }
        return started.name + ": " + started.description
    }

    private func pretty(_ input: [String: Any]) -> String {
        guard let data = try? JSONSerialization.data(withJSONObject: input, options: [.prettyPrinted, .sortedKeys]),
              let s = String(data: data, encoding: .utf8) else { return "\(input)" }
        return s
    }

    static func risk(forName name: String) -> BridgeProtocol.ToolRisk {
        switch name {
        case "bash": return .processExecution
        case "edit_file", "write_file": return .workspaceWrite
        default: return .readOnly
        }
    }
}
