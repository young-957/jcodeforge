import Foundation
import Observation

/// A Markdown region whose source is complete and will never be mutated again.
/// Stable IDs let SwiftUI retain the rendered view while only the live tail grows.
public struct MarkdownSegment: Identifiable, Equatable, Sendable {
    public let id: UUID
    public let source: String

    public init(id: UUID = UUID(), source: String) {
        self.id = id
        self.source = source
    }
}

/// Incremental Markdown source with a Codex-style stable region and mutable tail.
/// The canonical `rawText` always equals the exact concatenation of received deltas.
@Observable
public final class StreamingMarkdownDocument: @unchecked Sendable {
    /// A few-kilobyte stable chunk keeps both sides of the trade-off bounded:
    /// the live TextKit tail stays cheap while a 100K response does not create
    /// a hundred independent SwiftUI Markdown subtrees. Code-fence boundaries
    /// are still promoted immediately so copy/rendering semantics stay intact.
    private static let minimumStableBytes = 4 * 1_024

    public private(set) var segments: [MarkdownSegment]
    public private(set) var tail: String
    public private(set) var isStreaming: Bool
    public private(set) var revision: UInt64
    @ObservationIgnored public private(set) var sourceUTF8Count: Int
    /// The last already-coalesced provider delta. Native incremental renderers
    /// consume this on consecutive revisions instead of walking the full tail
    /// to rediscover a suffix.
    @ObservationIgnored public private(set) var latestDelta: String
    @ObservationIgnored private var scanner: TailScanner

    /// Canonical source is derived only when a caller explicitly asks for it.
    /// Keeping a second continuously-mutated copy doubled retained message memory
    /// and triggered copy-on-write on every presentation flush.
    public var rawText: String {
        var result = segments.reduce(into: "") { $0.append($1.source) }
        result.append(tail)
        return result
    }

    public init(text: String = "", streaming: Bool = true) {
        segments = []
        tail = text
        isStreaming = streaming
        revision = 0
        sourceUTF8Count = text.utf8.count
        latestDelta = text
        scanner = TailScanner()
        if streaming {
            scanner.append(text)
            promoteStablePrefix()
        } else {
            commitTail()
        }
    }

    public func append(_ delta: String) {
        guard !delta.isEmpty else { return }
        if !isStreaming { isStreaming = true }
        tail.append(delta)
        sourceUTF8Count += delta.utf8.count
        latestDelta = delta
        scanner.append(delta)
        revision &+= 1
        promoteStablePrefix()
    }

    public func finalize() {
        guard isStreaming || !tail.isEmpty else { return }
        commitTail()
        isStreaming = false
        latestDelta = ""
        revision &+= 1
    }

    /// Whether the mutable tail currently contains an unclosed fenced code block.
    public var tailHasOpenFence: Bool {
        scanner.openFence != nil
    }

    /// Language from an opening fence when the tail starts with that fence.
    public var tailFenceLanguage: String? {
        scanner.openFence?.language
    }

    /// UTF-8 offset where the visible contents of a pure live code fence begin.
    /// Exposing the offset lets the TextKit renderer append just the new suffix
    /// without allocating a full copy of a potentially very large open fence.
    public var liveTailContentUTF8Offset: Int {
        guard let fence = scanner.openFence,
              fence.startsAtBeginning,
              let offset = fence.contentStartOffset else {
            return 0
        }
        return offset
    }

    /// Lightweight text for the live tail. If it is a pure open code block, hide
    /// the fence marker while streaming; the canonical raw source is unchanged.
    public var liveTailText: String {
        let contentStartOffset = liveTailContentUTF8Offset
        guard contentStartOffset > 0,
              let contentStart = tail.index(atUTF8Offset: contentStartOffset) else {
            return tail
        }
        return String(tail[contentStart...])
    }

    private func promoteStablePrefix() {
        guard let boundaryOffset = scanner.stableBoundaryOffset,
              boundaryOffset > 0,
              boundaryOffset >= Self.minimumStableBytes
                || scanner.completedFenceSinceReset
                || scanner.openFence != nil,
              let boundary = tail.index(atUTF8Offset: boundaryOffset),
              boundary > tail.startIndex else {
            return
        }
        let source = String(tail[..<boundary])
        guard !source.isEmpty else { return }
        segments.append(MarkdownSegment(source: source))
        tail.removeSubrange(tail.startIndex..<boundary)
        scanner.reset(with: tail)
    }

    private func commitTail() {
        guard !tail.isEmpty else { return }
        segments.append(MarkdownSegment(source: tail))
        tail.removeAll(keepingCapacity: false)
        scanner.reset(with: "")
    }

    private struct OpenFence {
        let language: String?
        let startsAtBeginning: Bool
        let contentStartOffset: Int?
    }

    fileprivate struct FenceMarker: Sendable {
        let character: Character
        let length: Int
    }

    fileprivate static func openingFence(_ line: String) -> FenceMarker? {
        guard let first = line.first, first == "`" || first == "~" else { return nil }
        let count = line.prefix(while: { $0 == first }).count
        guard count >= 3 else { return nil }
        return FenceMarker(character: first, length: count)
    }

    fileprivate static func isClosingFence(_ line: String, marker: FenceMarker) -> Bool {
        let count = line.prefix(while: { $0 == marker.character }).count
        guard count >= marker.length else { return false }
        return line.dropFirst(count).trimmingCharacters(in: .whitespaces).isEmpty
    }

    private static func fenceLanguage(_ line: String, marker: FenceMarker) -> String? {
        let value = line.dropFirst(marker.length).trimmingCharacters(in: .whitespaces)
        return value.isEmpty ? nil : value
    }

    /// Incremental line scanner. Each received character is inspected once;
    /// querying fence metadata is O(1) for normal prose and open code blocks.
    private struct TailScanner: Sendable {
        private var currentLine = ""
        private var currentLineStartOffset = 0
        private var processedUTF8Bytes = 0
        private var activeMarker: FenceMarker?
        private var activeFence: OpenFence?
        private(set) var stableBoundaryOffset: Int?
        private(set) var completedFenceSinceReset = false

        var openFence: OpenFence? {
            if let marker = activeMarker {
                if currentLine.couldCloseFence(marker) {
                    return nil
                }
                return activeFence
            }
            guard let candidate = currentLine.openingFenceCandidate else { return nil }
            return OpenFence(
                language: StreamingMarkdownDocument.fenceLanguage(candidate.line, marker: candidate.marker),
                startsAtBeginning: currentLineStartOffset == 0,
                contentStartOffset: nil
            )
        }

        mutating func append(_ source: String) {
            for character in source {
                processedUTF8Bytes += character.utf8.count
                if character == "\n" {
                    processCompletedLine(endingAt: processedUTF8Bytes)
                    currentLine.removeAll(keepingCapacity: true)
                    currentLineStartOffset = processedUTF8Bytes
                } else {
                    currentLine.append(character)
                }
            }
        }

        mutating func reset(with source: String) {
            self = TailScanner()
            append(source)
        }

        private mutating func processCompletedLine(endingAt boundary: Int) {
            let line = currentLine.trimmingCharacters(
                in: CharacterSet.whitespaces.union(CharacterSet(charactersIn: "\r"))
            )
            if let marker = activeMarker {
                if StreamingMarkdownDocument.isClosingFence(line, marker: marker) {
                    activeMarker = nil
                    activeFence = nil
                    stableBoundaryOffset = boundary
                    completedFenceSinceReset = true
                }
            } else if let marker = StreamingMarkdownDocument.openingFence(line) {
                activeMarker = marker
                activeFence = OpenFence(
                    language: StreamingMarkdownDocument.fenceLanguage(line, marker: marker),
                    startsAtBeginning: currentLineStartOffset == 0,
                    contentStartOffset: boundary
                )
            } else if line.isEmpty {
                stableBoundaryOffset = boundary
            }
        }
    }
}

private extension String {
    func index(atUTF8Offset offset: Int) -> String.Index? {
        guard offset >= 0, offset <= utf8.count else { return nil }
        let utf8Index = utf8.index(utf8.startIndex, offsetBy: offset)
        return String.Index(utf8Index, within: self)
    }

    var openingFenceCandidate: (line: String, marker: StreamingMarkdownDocument.FenceMarker)? {
        guard let first = firstNonWhitespaceCharacter, first == "`" || first == "~" else {
            return nil
        }
        let line = trimmingCharacters(in: .whitespaces)
        guard let marker = StreamingMarkdownDocument.openingFence(line) else { return nil }
        return (line, marker)
    }

    func couldCloseFence(_ marker: StreamingMarkdownDocument.FenceMarker) -> Bool {
        guard firstNonWhitespaceCharacter == marker.character else { return false }
        return StreamingMarkdownDocument.isClosingFence(
            trimmingCharacters(in: .whitespaces),
            marker: marker
        )
    }

    var firstNonWhitespaceCharacter: Character? {
        first { !$0.isWhitespace }
    }
}
