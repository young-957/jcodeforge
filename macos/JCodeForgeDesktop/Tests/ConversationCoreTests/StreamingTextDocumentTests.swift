import Testing
@testable import ConversationCore

@Suite struct StreamingTextDocumentTests {
    @Test func preservesOrderAcrossStableChunksAndFinalFlush() {
        let document = StreamingTextDocument()
        let first = String(repeating: "a", count: 4_100)
        document.append(first)
        document.append("tail")

        #expect(document.segments.count == 1)
        #expect(document.tail == "tail")
        #expect(document.rawText == first + "tail")

        document.finalize()
        #expect(!document.isStreaming)
        #expect(document.tail.isEmpty)
        #expect(document.rawText == first + "tail")
    }
}
