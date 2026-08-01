import Foundation

/// Presentation-only recovery for the small mutable tail of streamed Markdown.
/// The canonical transcript remains untouched. Once a closing delimiter arrives,
/// the next parse naturally replaces the recovered text with real emphasis/code.
public enum MarkdownPresentationSanitizer {
    public static func tolerantInlineSource(_ source: String) -> String {
        var result = normalizePairs(in: source, delimiter: "**", trimsInteriorWhitespace: true)
        result = normalizePairs(in: result, delimiter: "__", trimsInteriorWhitespace: true)
        result = normalizePairs(in: result, delimiter: "~~", trimsInteriorWhitespace: true)
        result = normalizePairs(in: result, delimiter: "`", trimsInteriorWhitespace: false)
        return result
    }

    private static func normalizePairs(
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
}
