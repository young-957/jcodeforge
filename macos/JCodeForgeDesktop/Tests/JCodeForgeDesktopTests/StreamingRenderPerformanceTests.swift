import Foundation
import Testing
import AppKit
import ConversationCore
@testable import JCodeForgeDesktop

/// Baseline numbers for the streaming render hot path.
///
/// The prose branch of `NativeStreamingTextView.updateContent` currently
/// re-sanitizes and rebuilds the ENTIRE live tail on every 32ms flush. These
/// tests quantify how that cost grows with tail length so the fix (incremental
/// delta handling) can be measured before/after.
///
/// Run with: swift test --filter StreamingRenderPerformanceTests
@Suite struct StreamingRenderPerformanceTests {
    // MARK: - Sample generation

    /// Mixed Chinese/English markdown with headings, lists, quotes, tables,
    /// fences and inline emphasis — a realistic long LLM reply.
    private static func makeMarkdown(targetBytes: Int) -> String {
        let chunk = """
        ## 第 \(Self.sectionNumber) 节

        这是**加粗**和_斜体_的混合文本，包含 `inline code` 与 ~~删除线~~。
        中文内容：流式渲染的性能优化是一个**重要**话题，涉及 TextKit 布局与字符串处理。

        - 列表项一：alpha beta gamma delta
        - 列表项二：中文内容的列表项
        - 列表项三：\(String(repeating: "长文本内容 ", count: 6))

        > 引用：这是一个跨行引用的**示例**，用于展示 sanitizer 的逐行行为。

        | 列A | 列B | 列C |
        | --- | --- | --- |
        | 1 | 2 | 3 |

        ```swift
        func example(_ value: Int) -> Int {
            return value * 2
        }
        ```

        结尾段落，包含普通文本、`markers` 与中英混排内容。

        """
        var result = ""
        while result.utf8.count < targetBytes {
            result.append(chunk)
        }
        return result
    }

    private static let sectionNumber = 4180

    /// One flush's full prose path, mirroring the current implementation:
    /// sanitize whole tail -> build NSAttributedString -> prefix-compare + append.
    private static func fullProseFlush(tail: String, storage: NSMutableAttributedString, fontSize: CGFloat) {
        let sanitized = MarkdownPresentationSanitizer.visiblePlainText(tail)
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineSpacing = fontSize * 0.34
        paragraph.lineBreakMode = .byWordWrapping
        let newValue = NSAttributedString(string: sanitized, attributes: [
            .font: NSFont.systemFont(ofSize: fontSize),
            .foregroundColor: NSColor.labelColor,
            .paragraphStyle: paragraph,
        ])
        replaceOrAppend(newValue, into: storage)
    }

    private static func replaceOrAppend(_ newValue: NSAttributedString, into storage: NSMutableAttributedString) {
        guard storage.length <= newValue.length else {
            storage.setAttributedString(newValue)
            return
        }
        let prefix = newValue.attributedSubstring(from: NSRange(location: 0, length: storage.length))
        guard prefix.isEqual(to: storage) else {
            storage.setAttributedString(newValue)
            return
        }
        let suffixRange = NSRange(location: storage.length, length: newValue.length - storage.length)
        if suffixRange.length > 0 {
            storage.append(newValue.attributedSubstring(from: suffixRange))
        }
    }

    private static func microseconds(_ duration: Duration) -> Double {
        Double(duration.components.attoseconds) / 1e12
    }

    // MARK: - Baselines

    @Test func baselineSanitizeScalesWithTailLength() {
        let cases: [(label: String, bytes: Int)] = [
            ("1KB", 1_024), ("10KB", 10 * 1_024), ("100KB", 100 * 1_024),
        ]
        for c in cases {
            let text = Self.makeMarkdown(targetBytes: c.bytes)
            let runs = c.bytes <= 1_024 ? 100 : (c.bytes <= 10 * 1_024 ? 30 : 8)
            var total: Duration = .zero
            for _ in 0..<runs {
                total += ContinuousClock().measure {
                    _ = MarkdownPresentationSanitizer.visiblePlainText(text)
                }
            }
            let perRun = Self.microseconds(total) / Double(runs)
            print("[baseline] visiblePlainText \(c.label): \(Int(perRun)) µs/flush")
        }
    }

    @Test func baselineFullHotPathScalesWithTailLength() {
        let cases: [(label: String, bytes: Int)] = [
            ("1KB", 1_024), ("10KB", 10 * 1_024), ("100KB", 100 * 1_024),
        ]
        for c in cases {
            let tail = Self.makeMarkdown(targetBytes: c.bytes)
            let runs = c.bytes <= 1_024 ? 60 : (c.bytes <= 10 * 1_024 ? 20 : 6)
            var total: Duration = .zero
            for _ in 0..<runs {
                // A fresh storage per run mirrors a real grow: the prefix-compare
                // in replaceOrAppend then has to walk the whole previous text.
                let storage = NSMutableAttributedString()
                total += ContinuousClock().measure {
                    Self.fullProseFlush(tail: tail, storage: storage, fontSize: 14)
                }
            }
            let perRun = Self.microseconds(total) / Double(runs)
            print("[baseline] full prose flush \(c.label): \(Int(perRun)) µs/flush")
        }
    }

    /// What a single 32ms coalescer window would look like at 100KB if the
    /// reply had already streamed that far (i.e. steady-state worst case).
    @Test func baselineSteadyStateAt100KB() {
        let tail = Self.makeMarkdown(targetBytes: 100 * 1_024)
        let storage = NSMutableAttributedString()
        let runs = 20
        var total: Duration = .zero
        for _ in 0..<runs {
            total += ContinuousClock().measure {
                Self.fullProseFlush(tail: tail, storage: storage, fontSize: 14)
            }
        }
        let perRun = Self.microseconds(total) / Double(runs)
        print("[baseline] steady-state 100KB full flush: \(Int(perRun)) µs — 32ms window budget is 32,000 µs")
    }
}
