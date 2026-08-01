import Testing
@testable import ConversationCore

@Suite struct StreamingMarkdownDocumentTests {
    @Test func preservesExactTextAndStableSegmentIDs() {
        let document = StreamingMarkdownDocument()
        document.append(String(repeating: "First **paragraph**. ", count: 256) + "\n\n")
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
        #expect(document.liveTailContentUTF8Offset == "```swift\n".utf8.count)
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

    @Test func recoversStrongEmphasisAdjacentToChineseWithoutSyntheticWhitespace() {
        let value = MarkdownPresentationSanitizer.attributedInline(
            "是**面向流**的，是__非阻塞__的"
        )
        #expect(String(value.characters) == "是面向流的，是非阻塞的")
    }

    @Test func livePresentationDoesNotExposeBlockOrInlineMarkers() {
        let visible = MarkdownPresentationSanitizer.visiblePlainText("""
        ### 标题
        - **重点**
        > 引用
        | A | B |
        | --- | --- |
        """)
        #expect(visible.contains("标题"))
        #expect(visible.contains("• 重点"))
        #expect(visible.contains("引用"))
        #expect(visible.contains("A   B"))
        #expect(!visible.contains("###"))
        #expect(!visible.contains("**"))
        #expect(!visible.contains("---"))
    }
}
