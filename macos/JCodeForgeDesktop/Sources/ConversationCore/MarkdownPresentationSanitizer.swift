import Foundation

/// Presentation-only recovery for the small mutable tail of streamed Markdown.
/// The canonical transcript remains untouched. Once a closing delimiter arrives,
/// the next parse naturally replaces the recovered text with real emphasis/code.
public enum MarkdownPresentationSanitizer {
    /// A non-breaking space is treated as a Markdown delimiter boundary by
    /// Foundation. It is removed from the attributed result before display.
    private static let boundarySentinel: Character = "\u{00A0}"

    public static func tolerantInlineSource(_ source: String) -> String {
        // CommonMark deliberately does not recognize strong-emphasis markers
        // when both sides touch word characters. That rule is sensible for
        // Latin prose, but LLM output commonly emits Chinese such as
        // `是**面向流**的`. Foundation then exposes the asterisks to the
        // user. Temporary whitespace boundaries make the intent unambiguous;
        // `attributedInline` removes them after parsing.
        var result = normalizePairs(
            in: source,
            delimiter: "**",
            trimsInteriorWhitespace: true,
            wrapsWithBoundarySentinel: true
        )
        result = normalizePairs(
            in: result,
            delimiter: "__",
            trimsInteriorWhitespace: true,
            wrapsWithBoundarySentinel: true
        )
        result = normalizePairs(in: result, delimiter: "~~", trimsInteriorWhitespace: true)
        result = normalizePairs(in: result, delimiter: "`", trimsInteriorWhitespace: false)
        return result
    }

    /// Parses tolerant inline Markdown and removes presentation-only boundary
    /// sentinels while preserving the attributes Foundation produced.
    public static func attributedInline(_ source: String) -> AttributedString {
        let recovered = tolerantInlineSource(source)
        var result = (try? AttributedString(markdown: recovered)) ?? AttributedString(recovered)
        while let index = result.characters.firstIndex(of: boundarySentinel) {
            let end = result.characters.index(after: index)
            result.replaceSubrange(index..<end, with: AttributedString())
        }
        return result
    }

    /// Cheap presentation fallback used only while a streamed tail is mutable.
    /// It removes Markdown control tokens without building an AST or invoking
    /// Foundation's Markdown parser. The canonical transcript is untouched and
    /// the immutable segment receives full formatting on a background executor.
    public static func visiblePlainText(_ source: String) -> String {
        var insideFence = false
        let lines = source
            .replacingOccurrences(of: "\r\n", with: "\n")
            .split(omittingEmptySubsequences: false, whereSeparator: { $0 == "\n" })
        return lines.compactMap { rawLine -> String? in
            var line = String(rawLine)
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("```") || trimmed.hasPrefix("~~~") {
                insideFence.toggle()
                return nil
            }
            if !insideFence {
                if let headingEnd = headingPrefixEnd(in: line) {
                    line = String(line[headingEnd...])
                } else if trimmed.hasPrefix("- ")
                            || trimmed.hasPrefix("* ")
                            || trimmed.hasPrefix("+ ") {
                    line = "• " + String(trimmed.dropFirst(2))
                } else if trimmed.hasPrefix(">") {
                    line = String(trimmed.dropFirst()).trimmingCharacters(in: .whitespaces)
                } else if isRuleOrTableSeparator(trimmed) {
                    return nil
                } else if trimmed.hasPrefix("|"), trimmed.hasSuffix("|") {
                    line = trimmed
                        .dropFirst()
                        .dropLast()
                        .split(separator: "|", omittingEmptySubsequences: false)
                        .map { $0.trimmingCharacters(in: .whitespaces) }
                        .joined(separator: "   ")
                }
            }
            return strippingInlineControlTokens(from: line)
        }.joined(separator: "\n")
    }

    private static func headingPrefixEnd(in line: String) -> String.Index? {
        let firstContent = line.firstIndex(where: { !$0.isWhitespace }) ?? line.endIndex
        var cursor = firstContent
        var markerCount = 0
        while cursor < line.endIndex, line[cursor] == "#", markerCount < 6 {
            markerCount += 1
            cursor = line.index(after: cursor)
        }
        guard markerCount > 0, cursor < line.endIndex, line[cursor].isWhitespace else {
            return nil
        }
        while cursor < line.endIndex, line[cursor].isWhitespace {
            cursor = line.index(after: cursor)
        }
        return cursor
    }

    private static func isRuleOrTableSeparator(_ line: String) -> Bool {
        guard !line.isEmpty else { return false }
        if line.allSatisfy({ $0 == "-" || $0.isWhitespace }) { return true }
        guard line.contains("|") else { return false }
        return line.allSatisfy {
            $0 == "|" || $0 == "-" || $0 == ":" || $0.isWhitespace
        }
    }

    private static func strippingInlineControlTokens(from source: String) -> String {
        var result = tolerantInlineSource(source)
        for token in ["**", "__", "~~", "`"] {
            result = result.replacingOccurrences(of: token, with: "")
        }
        result.removeAll(where: { $0 == boundarySentinel })
        return result
    }

    private static func normalizePairs(
        in source: String,
        delimiter: String,
        trimsInteriorWhitespace: Bool,
        wrapsWithBoundarySentinel: Bool = false
    ) -> String {
        var remainder = source[...]
        var result = ""

        while let opening = remainder.range(of: delimiter) {
            result.append(contentsOf: remainder[..<opening.lowerBound])
            let afterOpening = remainder[opening.upperBound...]
            guard let closing = afterOpening.range(of: delimiter) else {
                // Preserve user-visible content, never an unfinished formatting
                // token. This is presentation recovery, not source mutation.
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
                    if wrapsWithBoundarySentinel { result.append(boundarySentinel) }
                    result.append(delimiter)
                    result.append(contentsOf: core)
                    result.append(delimiter)
                    if wrapsWithBoundarySentinel { result.append(boundarySentinel) }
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
}
