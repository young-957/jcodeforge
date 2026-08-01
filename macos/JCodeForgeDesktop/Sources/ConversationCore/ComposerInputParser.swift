import Foundation

/// Pure text transformations used by the SwiftUI composer. Keeping them out of
/// the view makes @-mention and slash-menu behavior deterministic and testable.
public enum ComposerInputParser {
    public static func trailingMentionQuery(in text: String) -> String? {
        guard let at = text.lastIndex(of: "@") else { return nil }
        if at > text.startIndex {
            let before = text[text.index(before: at)]
            guard before.isWhitespace else { return nil }
        }
        let suffix = text[text.index(after: at)...]
        guard !suffix.contains(where: { $0.isWhitespace || $0 == "{" || $0 == "}" }) else {
            return nil
        }
        return String(suffix)
    }

    public static func replacingTrailingMention(in text: String, with path: String) -> String {
        guard trailingMentionQuery(in: text) != nil,
              let at = text.lastIndex(of: "@") else {
            return appendingFileReferences([path], to: text)
        }
        var result = text
        result.replaceSubrange(at..., with: fileReferenceToken(path) + " ")
        return result
    }

    public static func slashCommandQuery(in text: String) -> String? {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("/"), !trimmed.contains(where: \Character.isWhitespace) else {
            return nil
        }
        return String(trimmed.dropFirst()).lowercased()
    }

    public static func fileReferenceToken(_ path: String) -> String {
        path.contains(where: \Character.isWhitespace) ? "@{\(path)}" : "@\(path)"
    }

    public static func appendingFileReferences(_ paths: [String], to text: String) -> String {
        guard !paths.isEmpty else { return text }
        let separator = text.isEmpty || text.last?.isWhitespace == true ? "" : " "
        return text + separator + paths.map(fileReferenceToken).joined(separator: " ") + " "
    }
}
