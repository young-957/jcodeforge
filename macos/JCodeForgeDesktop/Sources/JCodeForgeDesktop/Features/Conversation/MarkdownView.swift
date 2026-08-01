import Foundation
import SwiftUI
import os.signpost

/// Comfortable Markdown renderer for the conversation area. Inline formatting
/// (bold, italic, code, links) is delegated to Foundation's
/// `AttributedString(markdown:)`; block structure is split here and rendered
/// with native SwiftUI. Generous line spacing, soft code blocks, and a capped
/// reading width give it a prose feel rather than a text-editor look (design §5.3).
struct MarkdownView: View {
    let sourceID: UUID
    let sourceVersion: UInt64
    let text: String
    var fontSize: CGFloat = 14
    @State private var blocks: [ParsedBlock]?

    init(
        sourceID: UUID,
        sourceVersion: UInt64 = 0,
        text: String,
        fontSize: CGFloat = 14
    ) {
        self.sourceID = sourceID
        self.sourceVersion = sourceVersion
        self.text = text
        self.fontSize = fontSize
    }

    private var bodyFont: Font { .system(size: fontSize) }
    private var codeFont: Font { .system(size: fontSize - 1, design: .monospaced) }
    private var lineSpacing: CGFloat { fontSize * 0.34 }

    var body: some View {
        Group {
            if let blocks {
                VStack(alignment: .leading, spacing: 12) {
                    ForEach(blocks) { parsed in
                        render(parsed.block)
                    }
                }
            } else {
                // Never expose Markdown source while the background block parser
                // is warming up. This cheap presentation-only fallback removes
                // block markers and uses Foundation for inline emphasis.
                Text(Self.fallbackAttributed(text))
                    .font(bodyFont)
                    .lineSpacing(lineSpacing)
            }
        }
        .frame(maxWidth: 760, alignment: .leading)
        .fixedSize(horizontal: false, vertical: true)
        .textSelection(.enabled)
        .task(id: ParseRequest(sourceID: sourceID, version: sourceVersion)) {
            let parsed = await MarkdownParseCache.shared.blocks(
                for: sourceID,
                version: sourceVersion,
                source: text
            )
            guard !Task.isCancelled else { return }
            blocks = parsed
        }
    }

    // MARK: - Block model

    struct ParsedBlock: Identifiable, Sendable {
        let id: Int
        let block: Block
    }

    private struct ParseRequest: Hashable {
        let sourceID: UUID
        let version: UInt64
    }

    enum Block: Sendable {
        case heading(level: Int, AttributedString)
        case code(language: String?, String)
        case list(ordered: Bool, items: [AttributedString])
        case table(headers: [AttributedString], rows: [[AttributedString]])
        case quote(AttributedString)
        case rule
        case paragraph(AttributedString)
    }

    nonisolated static func parse(_ text: String) -> [ParsedBlock] {
        MarkdownMetrics.signposter.emitEvent("markdown.parse")
        var result: [Block] = []
        let lines = text.replacingOccurrences(of: "\r\n", with: "\n")
            .split(omittingEmptySubsequences: false, whereSeparator: { $0 == "\n" })
            .map(String.init)
        var i = 0
        while i < lines.count {
            let line = lines[i]
            if line.hasPrefix("```") {
                let lang = String(line.dropFirst(3)).trimmingCharacters(in: .whitespaces)
                var content: [String] = []
                i += 1
                while i < lines.count && !lines[i].hasPrefix("```") {
                    content.append(lines[i])
                    i += 1
                }
                if i < lines.count { i += 1 }
                result.append(.code(language: lang.isEmpty ? nil : lang, content.joined(separator: "\n")))
                continue
            }
            if let level = headingLevel(line) {
                result.append(.heading(
                    level: level,
                    inline(line.dropFirst(level).trimmingCharacters(in: .whitespaces))
                ))
                i += 1
                continue
            }
            if isTableStart(lines, at: i) {
                let rawHeaders = splitTableRow(lines[i])
                var rows: [[String]] = []
                i += 2 // header + separator
                while i < lines.count,
                      !lines[i].trimmingCharacters(in: .whitespaces).isEmpty,
                      lines[i].contains("|") {
                    rows.append(normalizedRow(splitTableRow(lines[i]), columns: rawHeaders.count))
                    i += 1
                }
                result.append(.table(
                    headers: rawHeaders.map(inline),
                    rows: rows.map { $0.map(inline) }
                ))
                continue
            }
            if line.hasPrefix("---") && line.allSatisfy({ $0 == "-" || $0 == "\n" }) {
                result.append(.rule); i += 1; continue
            }
            if line.hasPrefix(">") {
                var quoted: [String] = []
                while i < lines.count && lines[i].hasPrefix(">") {
                    quoted.append(String(lines[i].dropFirst()).trimmingCharacters(in: .whitespaces))
                    i += 1
                }
                result.append(.quote(inline(quoted.joined(separator: "\n"))))
                continue
            }
            if isListItem(line) {
                let ordered = line.first.map(\.isNumber) ?? false
                var items: [String] = []
                while i < lines.count && isListItem(lines[i]) {
                    items.append(strippedListMarker(lines[i]))
                    i += 1
                }
                result.append(.list(ordered: ordered, items: items.map(inline)))
                continue
            }
            if line.trimmingCharacters(in: .whitespaces).isEmpty { i += 1; continue }
            var para: [String] = []
            while i < lines.count {
                let l = lines[i]
                if l.trimmingCharacters(in: .whitespaces).isEmpty { break }
                if l.hasPrefix("```") || headingLevel(l) != nil || isListItem(l)
                    || l.hasPrefix(">") || isTableStart(lines, at: i) { break }
                para.append(l); i += 1
            }
            result.append(.paragraph(inline(para.joined(separator: " "))))
        }
        return result.enumerated().map { ParsedBlock(id: $0.offset, block: $0.element) }
    }

    // MARK: - Rendering

    @ViewBuilder
    private func render(_ block: Block) -> some View {
        switch block {
        case .heading(let level, let attributed):
            inlineText(attributed)
                .font(headingFont(level))
                .fontWeight(.semibold)
                .padding(.top, level <= 2 ? 4 : 2)
        case .code(let language, let content):
            CodeBlock(language: language, content: content, font: codeFont)
        case .list(let ordered, let items):
            VStack(alignment: .leading, spacing: 6) {
                ForEach(Array(items.enumerated()), id: \.offset) { index, item in
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(ordered ? "\(index + 1)." : "•")
                            .foregroundStyle(.secondary)
                            .frame(minWidth: ordered ? 18 : 12, alignment: .leading)
                        inlineText(item)
                    }
                }
            }
        case .table(let headers, let rows):
            ScrollView(.horizontal, showsIndicators: false) {
                Grid(alignment: .leading, horizontalSpacing: 18, verticalSpacing: 7) {
                    GridRow {
                        ForEach(headers.indices, id: \.self) { column in
                            inlineText(headers[column])
                                .fontWeight(.semibold)
                                .gridColumnAlignment(.leading)
                        }
                    }
                    Divider().gridCellColumns(max(1, headers.count))
                    ForEach(rows.indices, id: \.self) { row in
                        GridRow {
                            ForEach(headers.indices, id: \.self) { column in
                                inlineText(rows[row][column])
                            }
                        }
                    }
                }
                .padding(10)
            }
            .background(Color.secondary.opacity(0.05), in: RoundedRectangle(cornerRadius: 8))
            .overlay(RoundedRectangle(cornerRadius: 8).stroke(.separator.opacity(0.5)))
        case .quote(let attributed):
            inlineText(attributed)
                .padding(.leading, 12)
                .overlay(alignment: .leading) {
                    Rectangle().fill(.secondary.opacity(0.4)).frame(width: 3)
                }
                .foregroundStyle(.secondary)
        case .rule:
            Divider()
        case .paragraph(let attributed):
            inlineText(attributed)
        }
    }

    private func inlineText(_ attributed: AttributedString) -> some View {
        Text(attributed)
            .font(bodyFont)
            .lineSpacing(lineSpacing)
    }

    nonisolated private static func inline(_ string: String) -> AttributedString {
        let source = tolerantInlineSource(string)
        return (try? AttributedString(markdown: source)) ?? AttributedString(source)
    }

    /// Model output is occasionally one token away from valid CommonMark while
    /// streaming, or includes whitespace just inside a closing emphasis marker.
    /// Normalize those presentation-only cases without changing the canonical
    /// transcript. An unmatched marker is hidden until its closing token arrives.
    nonisolated private static func tolerantInlineSource(_ string: String) -> String {
        var result = normalizePairs(in: string, delimiter: "**", trimsInteriorWhitespace: true)
        result = normalizePairs(in: result, delimiter: "__", trimsInteriorWhitespace: true)
        result = normalizePairs(in: result, delimiter: "~~", trimsInteriorWhitespace: true)
        result = normalizePairs(in: result, delimiter: "`", trimsInteriorWhitespace: false)
        return result
    }

    nonisolated private static func normalizePairs(
        in source: String,
        delimiter: String,
        trimsInteriorWhitespace: Bool
    ) -> String {
        var remainder = source[...]
        var result = ""

        while let opening = remainder.range(of: delimiter) {
            result.append(contentsOf: remainder[..<opening.lowerBound])
            let afterOpening = remainder[opening.upperBound...]
            guard let closing = afterOpening.range(of: delimiter) else {
                // Keep the content, not the unfinished presentation token.
                result.append(contentsOf: afterOpening)
                return result
            }

            let content = String(afterOpening[..<closing.lowerBound])
            if trimsInteriorWhitespace {
                let leading = content.prefix(while: \Character.isWhitespace)
                let afterLeading = content.dropFirst(leading.count)
                let trailing = afterLeading.reversed().prefix(while: \Character.isWhitespace).reversed()
                let core = afterLeading.dropLast(trailing.count)
                if core.isEmpty {
                    result.append(contentsOf: content)
                } else {
                    result.append(contentsOf: leading)
                    result.append(delimiter)
                    result.append(contentsOf: core)
                    result.append(delimiter)
                    result.append(contentsOf: trailing)
                }
            } else {
                result.append(delimiter)
                result.append(contentsOf: content)
                result.append(delimiter)
            }
            remainder = afterOpening[closing.upperBound...]
        }

        result.append(contentsOf: remainder)
        return result
    }

    nonisolated private static func fallbackAttributed(_ source: String) -> AttributedString {
        var insideFence = false
        let visibleLines = source
            .replacingOccurrences(of: "\r\n", with: "\n")
            .split(omittingEmptySubsequences: false, whereSeparator: { $0 == "\n" })
            .compactMap { rawLine -> String? in
                let line = String(rawLine)
                let trimmed = line.trimmingCharacters(in: .whitespaces)
                if trimmed.hasPrefix("```") || trimmed.hasPrefix("~~~") {
                    insideFence.toggle()
                    return nil
                }
                if insideFence { return line }
                if let level = headingLevel(line) {
                    return String(line.dropFirst(level)).trimmingCharacters(in: .whitespaces)
                }
                if isListItem(line) {
                    return "• " + strippedListMarker(line)
                }
                if trimmed.hasPrefix(">") {
                    return String(trimmed.dropFirst()).trimmingCharacters(in: .whitespaces)
                }
                if !trimmed.isEmpty && trimmed.allSatisfy({ $0 == "-" }) {
                    return nil
                }
                return line
            }
        return inline(visibleLines.joined(separator: "\n"))
    }

    private func headingFont(_ level: Int) -> Font {
        switch level {
        case 1: return .system(size: fontSize + 7, weight: .semibold)
        case 2: return .system(size: fontSize + 4, weight: .semibold)
        case 3: return .system(size: fontSize + 2, weight: .semibold)
        default: return .system(size: fontSize, weight: .semibold)
        }
    }

    // MARK: - Line classification

    nonisolated private static func headingLevel(_ line: String) -> Int? {
        var count = 0
        for ch in line { if ch == "#" { count += 1 } else { break } }
        if count >= 1 && count <= 6 && line.count > count && line[line.index(line.startIndex, offsetBy: count)] == " " {
            return count
        }
        return nil
    }

    nonisolated private static func isListItem(_ line: String) -> Bool {
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        if trimmed.hasPrefix("- ") || trimmed.hasPrefix("* ") || trimmed.hasPrefix("+ ") { return true }
        if let dot = trimmed.firstIndex(of: ".") {
            let prefix = trimmed[..<dot]
            return !prefix.isEmpty && prefix.allSatisfy(\.isNumber)
                && trimmed.index(after: dot) < trimmed.endIndex
                && trimmed[trimmed.index(after: dot)] == " "
        }
        return false
    }

    nonisolated private static func strippedListMarker(_ line: String) -> String {
        let trimmed = line.trimmingCharacters(in: .whitespaces)
        if trimmed.hasPrefix("- ") || trimmed.hasPrefix("* ") || trimmed.hasPrefix("+ ") {
            return String(trimmed.dropFirst(2))
        }
        if let dot = trimmed.firstIndex(of: ".") {
            return String(trimmed[trimmed.index(after: dot)...]).trimmingCharacters(in: .whitespaces)
        }
        return trimmed
    }

    nonisolated private static func isTableStart(_ lines: [String], at index: Int) -> Bool {
        guard index >= 0, index + 1 < lines.count, lines[index].contains("|") else {
            return false
        }
        let headers = splitTableRow(lines[index])
        let separators = splitTableRow(lines[index + 1])
        guard headers.count >= 2, separators.count == headers.count else { return false }
        return separators.allSatisfy { cell in
            let trimmed = cell.trimmingCharacters(in: .whitespaces)
            let core = trimmed.trimmingCharacters(in: CharacterSet(charactersIn: ":"))
            return core.count >= 3 && core.allSatisfy { $0 == "-" }
        }
    }

    nonisolated private static func splitTableRow(_ line: String) -> [String] {
        var value = line.trimmingCharacters(in: .whitespaces)
        if value.hasPrefix("|") { value.removeFirst() }
        if value.hasSuffix("|") { value.removeLast() }
        return value.split(separator: "|", omittingEmptySubsequences: false)
            .map { $0.trimmingCharacters(in: .whitespaces) }
    }

    nonisolated private static func normalizedRow(_ row: [String], columns: Int) -> [String] {
        if row.count == columns { return row }
        if row.count > columns { return Array(row.prefix(columns)) }
        return row + Array(repeating: "", count: columns - row.count)
    }
}

/// Serial background parser plus bounded LRU. Stable segment UUIDs are the cache
/// keys, so SwiftUI can recreate value views freely without reparsing historical
/// Markdown. Both entry count and retained source size are capped.
private actor MarkdownParseCache {
    static let shared = MarkdownParseCache()

    private struct Entry {
        let blocks: [MarkdownView.ParsedBlock]
        let sourceBytes: Int
        var lastAccess: UInt64
    }

    private let maximumEntries = 96
    private let maximumSourceBytes = 2 * 1_024 * 1_024
    private struct Key: Hashable {
        let sourceID: UUID
        let version: UInt64
    }

    private var entries: [Key: Entry] = [:]
    private var retainedSourceBytes = 0
    private var accessCounter: UInt64 = 0

    func blocks(
        for id: UUID,
        version: UInt64,
        source: String
    ) -> [MarkdownView.ParsedBlock] {
        let key = Key(sourceID: id, version: version)
        accessCounter &+= 1
        if var cached = entries[key] {
            cached.lastAccess = accessCounter
            entries[key] = cached
            return cached.blocks
        }

        // Actor executors are independent of MainActor. Serial parsing avoids a
        // burst of 80 history rows monopolizing all cooperative pool threads.
        let parsed = MarkdownView.parse(source)
        let sourceBytes = source.utf8.count
        entries[key] = Entry(
            blocks: parsed,
            sourceBytes: sourceBytes,
            lastAccess: accessCounter
        )
        retainedSourceBytes += sourceBytes
        evictIfNeeded()
        return parsed
    }

    private func evictIfNeeded() {
        while entries.count > maximumEntries || retainedSourceBytes > maximumSourceBytes {
            guard let victim = entries.min(by: { $0.value.lastAccess < $1.value.lastAccess }) else {
                break
            }
            retainedSourceBytes -= victim.value.sourceBytes
            entries.removeValue(forKey: victim.key)
        }
    }
}

/// Soft, rounded code block with a language label and copy button.
private struct CodeBlock: View {
    @Environment(AppState.self) private var state
    let language: String?
    let content: String
    let font: Font

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                if let language {
                    Text(language).font(.caption2).foregroundStyle(.tertiary)
                }
                Spacer()
                Button {
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(content, forType: .string)
                } label: {
                    Image(systemName: "doc.on.doc").font(.caption2).foregroundStyle(.tertiary)
                }
                .buttonStyle(.plain)
                .help(state.tr("Copy output"))
            }
            .padding(.horizontal, 10)
            .padding(.vertical, 5)
            ScrollView(.horizontal, showsIndicators: false) {
                Text(content)
                    .font(font)
                    .textSelection(.enabled)
                    .padding(10)
            }
        }
        .background(Color.secondary.opacity(0.08), in: RoundedRectangle(cornerRadius: 8))
        .overlay(RoundedRectangle(cornerRadius: 8).stroke(.separator.opacity(0.6)))
    }
}
