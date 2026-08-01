import Testing
@testable import ConversationCore

@Suite struct ComposerInputParserTests {
    @Test func detectsAndReplacesTrailingMention() {
        #expect(ComposerInputParser.trailingMentionQuery(in: "inspect @src/ma") == "src/ma")
        #expect(
            ComposerInputParser.replacingTrailingMention(
                in: "inspect @src/ma",
                with: "src/main/App.java"
            ) == "inspect @src/main/App.java "
        )
    }

    @Test func wrapsPathsContainingSpaces() {
        #expect(ComposerInputParser.fileReferenceToken("docs/my plan.md") == "@{docs/my plan.md}")
        #expect(
            ComposerInputParser.appendingFileReferences(
                ["README.md", "docs/my plan.md"],
                to: "review"
            ) == "review @README.md @{docs/my plan.md} "
        )
    }

    @Test func recognizesOnlyAnUnfinishedSlashCommandToken() {
        #expect(ComposerInputParser.slashCommandQuery(in: "/qu") == "qu")
        #expect(ComposerInputParser.slashCommandQuery(in: "/queue next") == nil)
        #expect(ComposerInputParser.slashCommandQuery(in: "explain /queue") == nil)
    }
}
