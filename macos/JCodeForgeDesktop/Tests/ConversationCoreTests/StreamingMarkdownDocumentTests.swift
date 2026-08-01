import Testing
@testable import ConversationCore

@Suite struct StreamingMarkdownDocumentTests {
    @Test func preservesExactTextAndStableSegmentIDs() {
        let document = StreamingMarkdownDocument()
        document.append(String(repeating: "First **paragraph**. ", count: 64) + "\n\n")
        let stableID = document.segments.first?.id
        #expect(stableID != nil)
        document.append("Second paragraph")
        document.append(" continues.")

        #expect(document.segments.first?.id == stableID)
        #expect(document.rawText.hasSuffix("Second paragraph continues."))
        #expect(document.tail == "Second paragraph continues.")

        document.finalize()
        #expect(!document.isStreaming)
        #expect(document.tail.isEmpty)
        #expect(document.segments.map(\.source).joined() == document.rawText)
    }

    @Test func keepsIncompleteFenceInLiveTail() {
        let document = StreamingMarkdownDocument()
        document.append("Before.\n\n```swift\nlet value = 1\n")

        #expect(document.segments.map(\.source).joined() == "Before.\n\n")
        #expect(document.tailHasOpenFence)
        #expect(document.tailFenceLanguage == "swift")
        #expect(document.liveTailText == "let value = 1\n")

        document.append("```\n")
        #expect(!document.tailHasOpenFence)
        #expect(document.tail.isEmpty)
        #expect(document.segments.map(\.source).joined() == document.rawText)
    }

    @Test func handlesTwentyThousandCharacters() {
        let source = (0..<400).map { "Paragraph \($0): " + String(repeating: "x", count: 32) + "\n\n" }.joined()
        let document = StreamingMarkdownDocument()
        for chunkStart in stride(from: 0, to: source.count, by: 37) {
            let start = source.index(source.startIndex, offsetBy: chunkStart)
            let end = source.index(start, offsetBy: min(37, source.distance(from: start, to: source.endIndex)))
            document.append(String(source[start..<end]))
        }
        document.finalize()

        #expect(document.rawText == source)
        #expect(document.segments.map(\.source).joined() == source)
        #expect(document.segments.count < 40)
    }

    @Test func incrementallyHandlesLargeUnclosedFence() {
        let document = StreamingMarkdownDocument()
        document.append("Before.\n\n```swift\n")
        for _ in 0..<2_000 {
            document.append("let value = 1234567890\n")
        }

        #expect(document.tailHasOpenFence)
        #expect(document.tailFenceLanguage == "swift")
        #expect(document.rawText.hasSuffix("let value = 1234567890\n"))
        #expect(document.segments.count == 1)
    }
}
