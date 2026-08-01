import SwiftUI

/// Renders a unified diff with per-line +/- coloring and gray hunk headers.
/// New additions and deletions are also distinguished by a leading + / - sign
/// so they remain readable without color (design §6.6).
struct UnifiedDiffView: View {
    @Environment(AppState.self) private var state
    let text: String
    @State private var lines: [String]

    init(text: String) {
        self.text = text
        _lines = State(initialValue: Self.parse(text))
    }

    var body: some View {
        if text.isEmpty {
            Text(state.tr("No textual changes.")).font(.caption).foregroundStyle(.secondary).padding()
        } else {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(lines.indices, id: \.self) { index in
                        row(lines[index])
                    }
                }
                .padding(6)
            }
            .frame(maxWidth: .infinity)
            .onChange(of: text) { _, newText in
                lines = Self.parse(newText)
            }
        }
    }

    private static func parse(_ text: String) -> [String] {
        text.replacingOccurrences(of: "\r\n", with: "\n")
            .split(separator: "\n", omittingEmptySubsequences: false)
            .map(String.init)
    }

    private func row(_ line: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 0) {
            Text(line)
                .font(.system(size: 12, design: .monospaced))
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(background(line))
        }
    }

    private func background(_ line: String) -> Color {
        if line.hasPrefix("@@") { return Color.secondary.opacity(0.12) }
        if line.hasPrefix("+") { return Color.green.opacity(0.18) }
        if line.hasPrefix("-") { return Color.red.opacity(0.18) }
        return Color.clear
    }
}
