import Foundation
import Testing
@testable import JCodeForgeDesktop

@Suite struct MarkdownParserTests {
    @Test func parsesSupportedBlockKindsAwayFromMainActor() async {
        let source = """
        # Heading

        - one
        - two

        | A | B |
        | --- | --- |
        | 1 | 2 |

        > quote

        ```swift
        let value = 1
        ```
        """
        let blocks = await Task.detached {
            MarkdownView.parse(source)
        }.value

        #expect(blocks.count == 5)
        #expect(blocks.map(\.id) == Array(0..<blocks.count))
    }

    @Test func rendersLLMMarkdownWithoutPresentationMarkers() {
        let source = """
        **为什么这么设计？ **
        - ✅ **可测试性**：单元测试可以全部 mock
        - ✅ **可替换性**：换终端 UI 不用改

        ---

        ### 三、主循环：经典 ReAct 模式的优雅实现

        核心方法是 `runPending
        """

        let blocks = MarkdownView.parse(source)
        let visibleText = blocks.flatMap { parsed -> [String] in
            switch parsed.block {
            case .heading(_, let value), .quote(let value), .paragraph(let value):
                return [String(value.characters)]
            case .list(_, let values):
                return values.map { String($0.characters) }
            case .table(let headers, let rows):
                return (headers + rows.flatMap { $0 }).map { String($0.characters) }
            case .code(_, let value):
                return [value]
            case .rule:
                return []
            }
        }.joined(separator: "\n")

        #expect(visibleText.contains("为什么这么设计？"))
        #expect(visibleText.contains("可测试性"))
        #expect(visibleText.contains("三、主循环：经典 ReAct 模式的优雅实现"))
        #expect(visibleText.contains("核心方法是 runPending"))
        #expect(!visibleText.contains("**"))
        #expect(!visibleText.contains("###"))
        #expect(!visibleText.contains("`"))
    }

    @Test func rendersStrongEmphasisAdjacentToChineseWithoutLeakingMarkersOrSpaces() {
        let blocks = MarkdownView.parse("传统的 IO 是**面向流（Stream）**的，而 NIO 是__面向缓冲__的。")
        guard case .paragraph(let value) = blocks.first?.block else {
            Issue.record("Expected a paragraph")
            return
        }

        #expect(String(value.characters) == "传统的 IO 是面向流（Stream）的，而 NIO 是面向缓冲的。")
        let bridged = NSAttributedString(value)
        let firstStrong = (bridged.string as NSString).range(of: "面向流")
        #expect(firstStrong.location != NSNotFound)
        #expect(bridged.attribute(.inlinePresentationIntent, at: firstStrong.location, effectiveRange: nil) != nil)
    }
}
