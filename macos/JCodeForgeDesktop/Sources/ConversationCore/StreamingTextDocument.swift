import Foundation
import Observation

public struct StableTextSegment: Identifiable, Equatable, Sendable {
    public let id: UUID
    public let text: String

    public init(id: UUID = UUID(), text: String) {
        self.id = id
        self.text = text
    }
}

/// Incremental plain-text storage for long thinking/reasoning streams. Appends
/// mutate one reference and freeze bounded chunks, avoiding `existing + delta`
/// full-string copies and keeping historical SwiftUI text nodes stable.
@Observable
public final class StreamingTextDocument: @unchecked Sendable {
    private static let stableChunkBytes = 4 * 1_024

    public private(set) var segments: [StableTextSegment] = []
    public private(set) var tail: String
    public private(set) var isStreaming: Bool
    public private(set) var revision: UInt64 = 0
    @ObservationIgnored public private(set) var sourceUTF8Count: Int
    /// The last already-coalesced provider delta, for incremental renderers.
    @ObservationIgnored public private(set) var latestDelta: String
    @ObservationIgnored private var tailBytes: Int

    public init(text: String = "", streaming: Bool = true) {
        tail = text
        tailBytes = text.utf8.count
        sourceUTF8Count = tailBytes
        isStreaming = streaming
        latestDelta = text
        if streaming {
            promoteTailIfNeeded()
        } else {
            commitTail()
        }
    }

    public func append(_ delta: String) {
        guard !delta.isEmpty else { return }
        isStreaming = true
        tail.append(delta)
        latestDelta = delta
        let deltaBytes = delta.utf8.count
        tailBytes += deltaBytes
        sourceUTF8Count += deltaBytes
        revision &+= 1
        promoteTailIfNeeded()
    }

    public func finalize() {
        guard isStreaming || !tail.isEmpty else { return }
        commitTail()
        isStreaming = false
        latestDelta = ""
        revision &+= 1
    }

    public var rawText: String {
        var result = segments.reduce(into: "") { $0.append($1.text) }
        result.append(tail)
        return result
    }

    private func promoteTailIfNeeded() {
        guard tailBytes >= Self.stableChunkBytes else { return }
        commitTail()
    }

    private func commitTail() {
        guard !tail.isEmpty else { return }
        segments.append(StableTextSegment(text: tail))
        tail.removeAll(keepingCapacity: true)
        tailBytes = 0
    }
}
