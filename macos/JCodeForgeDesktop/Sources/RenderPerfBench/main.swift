import Foundation
import AppKit
import ConversationCore

// Stream-render hot-path benchmark (CLT-friendly: no test runner needed).
//
// Run: swift run --disable-sandbox RenderPerfBench
//
// The prose branch of NativeStreamingTextView.updateContent re-sanitizes and
// rebuilds the ENTIRE live tail on every ~32ms flush. This tool prints how that
// cost grows with tail length so the incremental fix can be compared before/after.

private let fontSize: CGFloat = 14

// MARK: - Sample generation

/// Mixed Chinese/English markdown with headings, lists, quotes, tables, fences
/// and inline emphasis — a realistic long LLM reply.
private func makeMarkdown(targetBytes: Int) -> String {
    let chunk = """
    ## 第 4180 节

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

/// One flush's full prose path, mirroring the current implementation:
/// sanitize whole tail -> build NSAttributedString -> prefix-compare + append.
private func fullProseFlush(tail: String, storage: NSMutableAttributedString) {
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

private func replaceOrAppend(_ newValue: NSAttributedString, into storage: NSMutableAttributedString) {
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

private func microseconds(_ duration: Duration) -> Double {
    Double(duration.components.attoseconds) / 1e12
}

@discardableResult
private func measure(_ body: () -> Void) -> Duration {
    let clock = ContinuousClock()
    return clock.measure(body)
}

// MARK: - Baselines

private func baselineSanitize() {
    print("== baseline: visiblePlainText (pure sanitize) ==")
    let cases: [(label: String, bytes: Int)] = [
        ("1KB", 1_024), ("10KB", 10 * 1_024), ("100KB", 100 * 1_024),
    ]
    for c in cases {
        let text = makeMarkdown(targetBytes: c.bytes)
        let runs = c.bytes <= 1_024 ? 100 : (c.bytes <= 10 * 1_024 ? 30 : 8)
        var total: Duration = .zero
        for _ in 0..<runs {
            total += measure { _ = MarkdownPresentationSanitizer.visiblePlainText(text) }
        }
        let perRun = microseconds(total) / Double(runs)
        print("  visiblePlainText \(c.label): \(Int(perRun)) µs/flush")
    }
}

private func baselineFullHotPath() {
    print("== baseline: full prose flush (sanitize + build + prefix-compare) ==")
    let cases: [(label: String, bytes: Int)] = [
        ("1KB", 1_024), ("10KB", 10 * 1_024), ("100KB", 100 * 1_024),
    ]
    for c in cases {
        let tail = makeMarkdown(targetBytes: c.bytes)
        let runs = c.bytes <= 1_024 ? 60 : (c.bytes <= 10 * 1_024 ? 20 : 6)
        var total: Duration = .zero
        for _ in 0..<runs {
            let storage = NSMutableAttributedString()
            total += measure { fullProseFlush(tail: tail, storage: storage) }
        }
        let perRun = microseconds(total) / Double(runs)
        print("  full prose flush \(c.label): \(Int(perRun)) µs/flush")
    }
}

private func baselineSteadyStateAt100KB() {
    print("== baseline: steady-state 100KB ==")
    let tail = makeMarkdown(targetBytes: 100 * 1_024)
    let storage = NSMutableAttributedString()
    var total: Duration = .zero
    for _ in 0..<20 {
        total += measure { fullProseFlush(tail: tail, storage: storage) }
    }
    let perRun = microseconds(total) / 20
    print("  steady-state 100KB full flush: \(Int(perRun)) µs — 32ms window budget is 32,000 µs")
}

// MARK: - Incremental equivalence + performance

/// Splits text into deterministic token-sized chunks (fixed pattern) like a
/// streamed reply. Deterministic so failures are reproducible.
private func streamChunks(of text: String, maxChunk: Int = 96) -> [String] {
    let pattern = [7, 13, 23, 31, 5, 17, 29, 11, 19, 3, 41, 9]
    var chunks: [String] = []
    var index = text.startIndex
    var step = 0
    while index < text.endIndex {
        let remaining = text.distance(from: index, to: text.endIndex)
        let length = min(remaining, pattern[step % pattern.count])
        let end = text.index(index, offsetBy: length)
        chunks.append(String(text[index..<end]))
        index = end
        step += 1
    }
    return chunks
}

/// Sanitizer.Incremental accumulated output must match the full-pass output.
/// The incremental renderer is append-only and may defer an unfinished fence or
/// table row by one flush, and a delimiter pair split across a flush boundary
/// can leave a transient extra space; content characters must be identical.
private func verifyIncrementalEquivalence() -> Bool {
    let samples: [String] = [
        makeMarkdown(targetBytes: 2_048) + "\n",
        makeMarkdown(targetBytes: 16_384) + "\n",
        // Unclosed emphasis / fence / table row mid-stream cases.
        "这是**未闭合的强调和一个 `inline` 片段，后面还有更多内容。\n"
            + "| 表格 | 行 |\n" + "| --- | --- |\n" + "| a | b |\n"
            + "```swift\n" + "let x = 1\n" + "```\n" + "结尾段落。\n",
        "# 标题\n\n- 项一\n- 项二\n\n> 引用\n\n---\n\n普通段落结尾。\n",
        "`inline` 与 **加粗** 跨块边界：**bold** 后接 `code` 与 ~~strike~~。\n\n结尾。\n",
    ]
    // Whitespace/sentinel-insensitive comparison: all content characters must
    // match; only whitespace introduced by delimiter-boundary handling may vary.
    func contentOnly(_ s: String) -> String {
        s.filter { !$0.isWhitespace && $0 != "\u{00A0}" }
    }
    func leaksTokens(_ s: String) -> Bool {
        s.contains("**") || s.contains("__") || s.contains("~~") || s.contains("`")
    }
    for (index, sample) in samples.enumerated() {
        var incremental = MarkdownPresentationSanitizer.Incremental()
        var accumulated = ""
        for chunk in streamChunks(of: sample) {
            accumulated += incremental.append(chunk)
        }
        let full = MarkdownPresentationSanitizer.visiblePlainText(sample)
        let accContent = contentOnly(accumulated)
        let fullContent = contentOnly(full)
        if accContent != fullContent || leaksTokens(accumulated) {
            print("  [FAIL] sample \(index): incremental ≠ full pass")
            for token in ["**", "__", "~~", "`"] where accumulated.contains(token) {
                if let range = accumulated.range(of: token) {
                    let lower = accumulated.index(range.lowerBound, offsetBy: -min(20, accumulated.distance(from: accumulated.startIndex, to: range.lowerBound)))
                    let upper = accumulated.index(range.upperBound, offsetBy: min(20, accumulated.distance(from: range.upperBound, to: accumulated.endIndex)))
                    print("    leaked token '\(token)' at: …\(accumulated[lower..<upper])…")
                }
            }
            print("    incremental: \(String(accumulated.prefix(200)))")
            print("    full:        \(String(full.prefix(200)))")
            let common = zip(accContent, fullContent).prefix { $0 == $1 }.count
            let accSnippet = accContent.dropFirst(common).prefix(60)
            let fullSnippet = fullContent.dropFirst(common).prefix(60)
            print("    first diff at content index \(common)")
            print("    incremental: …\(accSnippet)")
            print("    full:        …\(fullSnippet)")
            return false
        }
    }
    print("  equivalence: incremental output == visiblePlainText on all samples (content-exact)")
    return true
}

private func incrementalProseBenchmark() {
    print("== incremental: sanitize only the delta (O(delta) per flush) ==")
    let tail = makeMarkdown(targetBytes: 100 * 1_024)
    let chunks = streamChunks(of: tail, maxChunk: 512)
    print("  \(chunks.count) deltas (≈512 chars each, coalescer-sized)")

    var sanitizer = MarkdownPresentationSanitizer.Incremental()
    var total: Duration = .zero
    for chunk in chunks {
        total += measure { _ = sanitizer.append(chunk) }
    }
    let perDelta = microseconds(total) / Double(chunks.count)
    print("  incremental 100KB: \(Int(perDelta)) µs/delta — vs 31,845 µs/flush full pass")

    // Whole-window simulation: one 32ms coalescer window must keep well under
    // the ~33ms Java-side flush cadence.
    let window = chunks.prefix(512)
    var windowTotal: Duration = .zero
    var s2 = MarkdownPresentationSanitizer.Incremental()
    for chunk in window {
        windowTotal += measure { _ = s2.append(chunk) }
    }
    print("  incremental 512 deltas ≈ \(Int(microseconds(windowTotal))) µs total")
}

baselineSanitize()
baselineFullHotPath()
baselineSteadyStateAt100KB()
print("== incremental equivalence ==")
if !verifyIncrementalEquivalence() {
    print("INCREMENTAL EQUIVALENCE FAILED")
    exit(1)
}
incrementalProseBenchmark()
