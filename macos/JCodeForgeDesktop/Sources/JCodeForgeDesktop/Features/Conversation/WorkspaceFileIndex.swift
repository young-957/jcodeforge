import Foundation

/// Validates file-picker and drag/drop URLs before the composer turns them into
/// workspace-relative @ references. The searchable index itself comes from the
/// Java Bridge so recursive workspace I/O stays outside the SwiftUI process.
enum WorkspaceFileIndex {
    static func acceptedRelativePaths(urls: [URL], rootPath: String) -> [String] {
        let root = URL(fileURLWithPath: rootPath).standardizedFileURL
        return urls.compactMap { relativePath(for: $0.standardizedFileURL, inside: root) }
    }

    private static func relativePath(for url: URL, inside root: URL) -> String? {
        let rootComponents = root.pathComponents
        let fileComponents = url.pathComponents
        guard fileComponents.count > rootComponents.count,
              Array(fileComponents.prefix(rootComponents.count)) == rootComponents else {
            return nil
        }
        return fileComponents.dropFirst(rootComponents.count).joined(separator: "/")
    }
}

/// Immutable, Sendable search snapshot built when the Bridge workspace index
/// changes. Matching can run on a detached utility task without touching any
/// SwiftUI or MainActor state.
struct WorkspaceFileSearchIndex: Sendable {
    private struct Entry: Sendable {
        let path: String
        let normalizedPath: String
    }

    private let entries: [Entry]

    init(paths: [String] = []) {
        entries = paths.map { Entry(path: $0, normalizedPath: $0.lowercased()) }
    }

    func matches(query: String, limit: Int = 8) -> [String] {
        let boundedLimit = max(1, limit)
        let normalizedQuery = query.lowercased()
        var result: [String] = []
        result.reserveCapacity(boundedLimit)
        for entry in entries {
            if normalizedQuery.isEmpty || entry.normalizedPath.contains(normalizedQuery) {
                result.append(entry.path)
                if result.count == boundedLimit { break }
            }
        }
        return result
    }
}
