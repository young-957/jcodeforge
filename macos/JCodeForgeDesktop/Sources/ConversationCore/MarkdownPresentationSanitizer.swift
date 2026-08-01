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

    fileprivate static func headingPrefixEnd(in line: String) -> String.Index? {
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

    fileprivate static func isRuleOrTableSeparator(_ line: String) -> Bool {
        guard !line.isEmpty else { return false }
        if line.allSatisfy({ $0 == "-" || $0.isWhitespace }) { return true }
        guard line.contains("|") else { return false }
        return line.allSatisfy {
            $0 == "|" || $0 == "-" || $0 == ":" || $0.isWhitespace
        }
    }

    fileprivate static func strippingInlineControlTokens(from source: String) -> String {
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

// MARK: - Incremental line sanitizer

public extension MarkdownPresentationSanitizer {
    /// Line-based incremental sanitizer for the mutable streaming tail.
    ///
    /// `visiblePlainText` re-scans the whole tail on every flush, so a long
    /// reply costs O(tail) main-thread work ~30 times per second. This type
    /// processes only the incoming delta, line by line, and keeps the two
    /// cross-line states `visiblePlainText` needs (inside-fence, unfinished
    /// line) between calls. Each line is sanitized by the exact same rules as
    /// the full pass, so for any input whose last line is terminated by `\n`
    /// the accumulated output equals `visiblePlainText(wholeText)`.
    ///
    /// Two line kinds are intentionally deferred until they complete: fence
    /// marker lines (their open/close state must toggle exactly once) and
    /// table rows (reshaping `| a | b |` needs the trailing `|`, and the
    /// rendered storage is append-only). They are rare in streamed prose, and
    /// deferring them only delays their appearance by one flush window.
    struct Incremental: Sendable {
        private var pendingLine = ""
        /// How many characters of `pendingLine` have already been appended to
        /// the rendered storage. Rendered content is never revisited, so a
        /// continuation only strips inline tokens from its newly arrived part.
        private var pendingShownCount = 0
        /// Whether the next content line needs a leading newline. Persisted
        /// across appends: a line terminator is emitted when the NEXT line
        /// arrives, so the storage never ends with a trailing `\n` (which
        /// would add a phantom line to TextKit's used-rect height).
        private var needsSeparator = false
        /// A delimiter-start character (`*`, `_`, `~`) left over at the end of
        /// a partial line (an odd run). It is not rendered until the next delta
        /// decides whether it pairs with a closing delimiter, so it can never
        /// leak a stray character into the UI.
        private var pendingDeferredDelimiter = ""
        private var inFence = false

        public init() {}

        /// Feeds the next raw delta and returns the sanitized text to append
        /// to the rendered storage. The storage stays append-only: content
        /// already returned is never revisited.
        public mutating func append(_ delta: String) -> String {
            let normalized = delta.replacingOccurrences(of: "\r\n", with: "\n")
            pendingLine.append(normalized)
            var result = ""
            var needSeparator = needsSeparator
            var cursor = pendingLine.startIndex
            while let newline = pendingLine[cursor...].firstIndex(of: "\n") {
                let line = String(pendingLine[cursor..<newline])
                cursor = pendingLine.index(after: newline)
                let alreadyShown = min(pendingShownCount, line.count)
                if alreadyShown > 0 {
                    // The line's head was rendered in a previous flush (its
                    // line-start rules already applied). Only strip inline
                    // control tokens from the newly arrived continuation,
                    // re-joining any deferred delimiter-start character.
                    // Skip past the deferred delimiter-start character: it is
                    // re-joined below, so starting at pendingShownCount would
                    // duplicate it (e.g. `***` instead of `**`).
                    let start = line.index(line.startIndex, offsetBy: alreadyShown + pendingDeferredDelimiter.count)
                    let continuation = pendingDeferredDelimiter + String(line[start...])
                    pendingDeferredDelimiter = ""
                    let stripped = MarkdownPresentationSanitizer.strippingInlineControlTokens(from: continuation)
                    if !stripped.isEmpty {
                        if needSeparator {
                            result.append("\n")
                            needSeparator = false
                        }
                        result.append(stripped)
                    }
                    // The line is complete now; its terminator belongs to the
                    // next content line.
                    needSeparator = true
                } else if let sanitized = sanitizeCompleteLine(line) {
                    if needSeparator {
                        result.append("\n")
                        needSeparator = false
                    }
                    result.append(sanitized)
                    needSeparator = true
                }
                pendingShownCount = 0
            }
            let remainder = String(pendingLine[cursor...])
            if !remainder.isEmpty {
                if pendingShownCount > 0 {
                    // Continuation of an already-rendered partial line.
                    let start = remainder.index(remainder.startIndex, offsetBy: pendingShownCount + pendingDeferredDelimiter.count)
                    let deferred = Self.trailingUnpairedDelimiterCount(of: remainder)
                    let continuation = pendingDeferredDelimiter + String(remainder[start...])
                    pendingDeferredDelimiter = ""
                    var stripped = MarkdownPresentationSanitizer.strippingInlineControlTokens(from: continuation)
                    if deferred == 1, !stripped.isEmpty {
                        stripped.removeLast()
                    }
                    if !stripped.isEmpty {
                        if needSeparator {
                            result.append("\n")
                            needSeparator = false
                        }
                        result.append(stripped)
                    }
                    pendingShownCount = remainder.count - deferred
                    if deferred == 1 {
                        pendingDeferredDelimiter = String(remainder.last!)
                    }
                    // A partial line ends without `\n`; the next continuation
                    // glues onto it, so no separator is owed.
                    needSeparator = false
                } else if let sanitized = sanitizePartialLine(remainder) {
                    let deferred = Self.trailingUnpairedDelimiterCount(of: remainder)
                    var visible = sanitized
                    if deferred == 1, !visible.isEmpty {
                        visible.removeLast()
                    }
                    if !visible.isEmpty {
                        if needSeparator {
                            result.append("\n")
                            needSeparator = false
                        }
                        result.append(visible)
                    }
                    pendingShownCount = remainder.count - deferred
                    if deferred == 1 {
                        pendingDeferredDelimiter = String(remainder.last!)
                    }
                    needSeparator = false
                } else {
                    // Deferred line (fence marker / table row): nothing shown,
                    // any owed separator is still owed.
                    pendingShownCount = 0
                }
            } else {
                pendingShownCount = 0
            }
            needsSeparator = needSeparator
            pendingLine = remainder
            return result
        }

        /// Clears line/fence state. Call when the rendered storage is rebuilt
        /// (style switch, view reset) so state cannot leak across regions.
        public mutating func reset() {
            pendingLine = ""
            pendingShownCount = 0
            needsSeparator = false
            pendingDeferredDelimiter = ""
            inFence = false
        }

        /// A trailing run of an odd number of delimiter-start characters
        /// (`*`, `_`, `~`) is an unpaired opener; hide its last character until
        /// the next delta can decide the pairing. Even runs (`**`, `~~~~`) are
        /// safe: an unclosed full delimiter is stripped by the token pass.
        private static func trailingUnpairedDelimiterCount(of source: String) -> Int {
            guard let last = source.last, last == "*" || last == "_" || last == "~" else {
                return 0
            }
            var count = 0
            var index = source.endIndex
            while index > source.startIndex {
                let previous = source.index(before: index)
                guard source[previous] == last else { break }
                count += 1
                index = previous
            }
            return count % 2 == 1 ? 1 : 0
        }

        // MARK: Line handling

        /// A line terminated by `\n`: every rule applies, including fence
        /// toggling and table reshaping.
        private mutating func sanitizeCompleteLine(_ rawLine: String) -> String? {
            var line = String(rawLine)
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("```") || trimmed.hasPrefix("~~~") {
                inFence.toggle()
                return nil
            }
            return sanitizeLineContent(&line, trimmed: trimmed)
        }

        /// The last, not-yet-terminated line. Line-start rules are already
        /// decidable (heading/list/quote markers are leading), so they apply
        /// exactly as in the full pass and the result never changes once the
        /// line completes — except for fence markers and table rows, which are
        /// deferred to `sanitizeCompleteLine`.
        private mutating func sanitizePartialLine(_ rawLine: String) -> String? {
            var line = String(rawLine)
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            if trimmed.hasPrefix("```") || trimmed.hasPrefix("~~~") {
                // Fence markers must toggle exactly once; wait for the `\n`.
                return nil
            }
            // A 1-2 char backtick/tilde run may be the start of a fence marker
            // (inside a fence too: a closing marker split across deltas). Wait
            // for the `\n` so the marker is never consumed as inline content
            // and the fence toggles exactly once.
            if (trimmed.hasPrefix("`") && !trimmed.hasPrefix("```"))
                || (trimmed.hasPrefix("~") && !trimmed.hasPrefix("~~~")) {
                return nil
            }
            if !inFence {
                if trimmed.hasPrefix("|") {
                    // Table reshape depends on the trailing `|`; wait for the `\n`.
                    return nil
                }
                // A line-start marker that is not yet decidable: a `#` run
                // without the confirming space (heading), or a lone `-`/`*`/`+`
                // (list marker). Rendering it now would leak the marker because
                // the rendered storage is append-only; wait for the `\n`.
                if trimmed.allSatisfy({ $0 == "#" }) || trimmed == "-" || trimmed == "*" || trimmed == "+" {
                    return nil
                }
            }
            return sanitizeLineContent(&line, trimmed: trimmed)
        }

        private mutating func sanitizeLineContent(_ line: inout String, trimmed: String) -> String? {
            if !inFence {
                if let headingEnd = MarkdownPresentationSanitizer.headingPrefixEnd(in: line) {
                    line = String(line[headingEnd...])
                } else if trimmed.hasPrefix("- ")
                            || trimmed.hasPrefix("* ")
                            || trimmed.hasPrefix("+ ") {
                    line = "• " + String(trimmed.dropFirst(2))
                } else if trimmed.hasPrefix(">") {
                    line = String(trimmed.dropFirst()).trimmingCharacters(in: .whitespaces)
                } else if MarkdownPresentationSanitizer.isRuleOrTableSeparator(trimmed) {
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
            return MarkdownPresentationSanitizer.strippingInlineControlTokens(from: line)
        }
    }
}
