import AppKit
import SwiftUI
import ConversationCore

/// TextKit-backed renderer for the mutable tail of an assistant response.
///
/// SwiftUI `Text` is excellent for immutable prose, but continuously changing a
/// multi-line `Text` inside a `ScrollViewReader` makes SwiftUI rebuild text
/// layout and selection metadata on every stream flush. This view keeps one
/// `NSTextStorage` alive and appends the common case in place. It intentionally
/// owns no scroll view: the conversation timeline remains the single scroll
/// owner, so nested scrolling and gesture arbitration cannot feed back into
/// layout.
struct NativeStreamingTextView: NSViewRepresentable {
    private static let maximumLayoutHeight: CGFloat = 10_000_000
    enum Style: Equatable {
        case prose
        case code
        /// Raw incremental text (thinking/reasoning): no markdown sanitizing,
        /// system font, appended in place like code.
        case plain
    }

    let source: String
    let sourceRevision: UInt64
    let latestDelta: String
    var visibleContentStartUTF8Offset = 0
    let fontSize: CGFloat
    let style: Style

    func makeNSView(context: Context) -> IntrinsicTextView {
        let view = IntrinsicTextView()
        view.isEditable = false
        view.isSelectable = false
        view.isRichText = true
        view.drawsBackground = false
        view.backgroundColor = .clear
        view.textContainerInset = .zero
        view.textContainer?.lineFragmentPadding = 0
        view.textContainer?.widthTracksTextView = false
        view.isHorizontallyResizable = false
        view.isVerticallyResizable = true
        view.usesFindBar = false
        view.allowsUndo = false
        view.setAccessibilityLabel("JCodeForge response in progress")
        return view
    }

    func updateNSView(_ view: IntrinsicTextView, context: Context) {
        view.updateContent(
            source: source,
            sourceRevision: sourceRevision,
            latestDelta: latestDelta,
            visibleContentStartUTF8Offset: visibleContentStartUTF8Offset,
            fontSize: fontSize,
            style: style
        )
    }

    func sizeThatFits(
        _ proposal: ProposedViewSize,
        nsView: IntrinsicTextView,
        context: Context
    ) -> CGSize? {
        let width = max(1, min(760, proposal.width ?? 760))
        return CGSize(width: width, height: nsView.height(fittingWidth: width))
    }

}

extension NativeStreamingTextView {
    final class IntrinsicTextView: NSTextView {
        private var lastMeasuredWidth: CGFloat = 0
        private var lastSourceUTF8Count = 0
        private var lastSourceRevision: UInt64?
        private var lastVisibleContentStartUTF8Offset = 0
        private var lastFontSize: CGFloat?
        private var lastStyle: Style?
        /// Cross-flush line/fence state for the prose incremental path.
        private var proseSanitizer = MarkdownPresentationSanitizer.Incremental()

        func updateContent(
            source: String,
            sourceRevision: UInt64,
            latestDelta: String,
            visibleContentStartUTF8Offset: Int,
            fontSize: CGFloat,
            style: Style
        ) {
            guard let storage = textStorage else { return }
            let sourceByteCount = source.utf8.count

            if style != .prose,
               lastStyle == style,
               lastFontSize == fontSize,
               lastVisibleContentStartUTF8Offset == visibleContentStartUTF8Offset,
               lastSourceRevision.map({ sourceRevision == ($0 &+ 1) }) == true,
               !latestDelta.isEmpty {
                storage.append(Self.rawContent(latestDelta, fontSize: fontSize, style: style))
            } else if style != .prose,
                      lastStyle == style,
                      lastFontSize == fontSize,
                      lastVisibleContentStartUTF8Offset == visibleContentStartUTF8Offset,
                      sourceByteCount == lastSourceUTF8Count {
                // A SwiftUI update unrelated to the source; TextKit already
                // contains the correct content.
            } else if style == .prose,
                      lastStyle == style,
                      lastFontSize == fontSize,
                      lastVisibleContentStartUTF8Offset == visibleContentStartUTF8Offset,
                      lastSourceRevision.map({ sourceRevision == ($0 &+ 1) }) == true,
                      !latestDelta.isEmpty {
                // Incremental path: sanitize only the new delta, line by line,
                // and append to the existing storage. Keeps every flush O(delta)
                // instead of re-sanitizing/rebuilding the whole tail (which at
                // 100KB cost ~32ms — an entire 32ms flush window).
                let sanitized = proseSanitizer.append(latestDelta)
                if !sanitized.isEmpty {
                    storage.append(Self.proseContent(sanitized, fontSize: fontSize))
                }
            } else {
                proseSanitizer.reset()
                let visibleSource: String
                if visibleContentStartUTF8Offset > 0,
                   let start = source.index(atUTF8Offset: visibleContentStartUTF8Offset) {
                    visibleSource = String(source[start...])
                } else {
                    visibleSource = source
                }

                let rendered: NSAttributedString
                switch style {
                case .prose:
                    rendered = Self.proseContent(
                        MarkdownPresentationSanitizer.visiblePlainText(visibleSource),
                        fontSize: fontSize
                    )
                case .code, .plain:
                    rendered = Self.rawContent(visibleSource, fontSize: fontSize, style: style)
                }
                replaceOrAppend(rendered, in: storage)
            }

            lastSourceUTF8Count = sourceByteCount
            lastSourceRevision = sourceRevision
            lastVisibleContentStartUTF8Offset = visibleContentStartUTF8Offset
            lastFontSize = fontSize
            lastStyle = style

            invalidateIntrinsicContentSize()
            needsLayout = true
        }

        private func replaceOrAppend(
            _ newValue: NSAttributedString,
            in storage: NSTextStorage
        ) {
            guard storage.length <= newValue.length else {
                storage.setAttributedString(newValue)
                return
            }
            let prefix = newValue.attributedSubstring(
                from: NSRange(location: 0, length: storage.length)
            )
            guard prefix.isEqual(to: storage) else {
                storage.setAttributedString(newValue)
                return
            }
            let suffixRange = NSRange(
                location: storage.length,
                length: newValue.length - storage.length
            )
            if suffixRange.length > 0 {
                storage.append(newValue.attributedSubstring(from: suffixRange))
            }
        }

        private static func rawContent(_ source: String, fontSize: CGFloat, style: Style) -> NSAttributedString {
            let paragraph = NSMutableParagraphStyle()
            paragraph.lineSpacing = fontSize * 0.34
            let font: NSFont
            switch style {
            case .code:
                font = .monospacedSystemFont(
                    ofSize: max(10, fontSize - 1),
                    weight: .regular
                )
            case .prose, .plain:
                font = .systemFont(ofSize: fontSize)
            }
            return NSAttributedString(
                string: source,
                attributes: [
                    .font: font,
                    .foregroundColor: style == .plain
                        ? NSColor.secondaryLabelColor
                        : NSColor.labelColor,
                    .paragraphStyle: paragraph,
                ]
            )
        }

        private static func proseContent(_ source: String, fontSize: CGFloat) -> NSAttributedString {
            let paragraph = NSMutableParagraphStyle()
            paragraph.lineSpacing = fontSize * 0.34
            paragraph.lineBreakMode = .byWordWrapping
            return NSAttributedString(
                string: source,
                attributes: [
                    .font: NSFont.systemFont(ofSize: fontSize),
                    .foregroundColor: NSColor.labelColor,
                    .paragraphStyle: paragraph,
                ]
            )
        }

        func height(fittingWidth width: CGFloat) -> CGFloat {
            let usableWidth = max(1, width - textContainerInset.width * 2)
            if lastMeasuredWidth != usableWidth {
                lastMeasuredWidth = usableWidth
                textContainer?.containerSize = NSSize(
                    width: usableWidth,
                    height: NativeStreamingTextView.maximumLayoutHeight
                )
                layoutManager?.invalidateLayout(
                    forCharacterRange: NSRange(location: 0, length: textStorage?.length ?? 0),
                    actualCharacterRange: nil
                )
            }
            guard let textContainer, let layoutManager else {
                return ceil(font?.boundingRectForFont.height ?? 18)
            }
            layoutManager.ensureLayout(for: textContainer)
            let used = layoutManager.usedRect(for: textContainer)
            return max(1, ceil(used.height + textContainerInset.height * 2))
        }

        override var intrinsicContentSize: NSSize {
            let width = bounds.width > 0 ? bounds.width : max(1, lastMeasuredWidth)
            return NSSize(width: NSView.noIntrinsicMetric, height: height(fittingWidth: width))
        }
    }
}

private extension String {
    func index(atUTF8Offset offset: Int) -> String.Index? {
        guard offset >= 0, offset <= utf8.count else { return nil }
        let utf8Index = utf8.index(utf8.startIndex, offsetBy: offset)
        return String.Index(utf8Index, within: self)
    }
}

/// Completed fenced-code renderer. Long code is isolated in its own TextKit
/// viewport with native horizontal/vertical scrolling, so a 100K block does not
/// force the outer SwiftUI conversation to materialize its full layout height.
struct NativeCodeBlockTextView: NSViewRepresentable {
    private static let maximumLayoutDimension: CGFloat = 10_000_000
    let source: String
    let fontSize: CGFloat

    var preferredHeight: CGFloat {
        var visibleLines = 1
        for byte in source.utf8 where byte == 0x0A {
            visibleLines += 1
            if visibleLines >= 20 { break }
        }
        let lineHeight = NSFont.monospacedSystemFont(
            ofSize: max(10, fontSize - 1),
            weight: .regular
        ).boundingRectForFont.height + 4
        return min(360, max(56, CGFloat(visibleLines) * lineHeight + 16))
    }

    func makeNSView(context: Context) -> NSScrollView {
        let scrollView = NSScrollView()
        scrollView.drawsBackground = false
        scrollView.borderType = .noBorder
        scrollView.hasHorizontalScroller = true
        scrollView.hasVerticalScroller = true
        scrollView.autohidesScrollers = true

        let textView = NSTextView(frame: .zero)
        textView.isEditable = false
        textView.isSelectable = true
        textView.isRichText = false
        textView.drawsBackground = false
        textView.backgroundColor = .clear
        textView.font = .monospacedSystemFont(
            ofSize: max(10, fontSize - 1),
            weight: .regular
        )
        textView.textColor = .labelColor
        textView.textContainerInset = NSSize(width: 10, height: 8)
        textView.textContainer?.lineFragmentPadding = 0
        textView.textContainer?.widthTracksTextView = false
        textView.textContainer?.containerSize = NSSize(
            width: Self.maximumLayoutDimension,
            height: Self.maximumLayoutDimension
        )
        textView.isHorizontallyResizable = true
        textView.isVerticallyResizable = true
        textView.minSize = .zero
        textView.maxSize = NSSize(
            width: Self.maximumLayoutDimension,
            height: Self.maximumLayoutDimension
        )
        scrollView.documentView = textView
        return scrollView
    }

    func updateNSView(_ scrollView: NSScrollView, context: Context) {
        guard let textView = scrollView.documentView as? NSTextView else { return }
        let font = NSFont.monospacedSystemFont(
            ofSize: max(10, fontSize - 1),
            weight: .regular
        )
        if textView.string != source || textView.font != font {
            textView.font = font
            textView.string = source
            if let textContainer = textView.textContainer,
               let layoutManager = textView.layoutManager {
                layoutManager.ensureLayout(for: textContainer)
            }
            let used = textView.layoutManager.flatMap { manager in
                textView.textContainer.map { manager.usedRect(for: $0) }
            } ?? .zero
            let horizontalInsets = textView.textContainerInset.width * 2
            let verticalInsets = textView.textContainerInset.height * 2
            textView.frame.size = NSSize(
                width: Self.positiveFiniteMaximum(
                    1,
                    scrollView.contentSize.width,
                    used.width + horizontalInsets
                ),
                height: Self.positiveFiniteMaximum(
                    1,
                    preferredHeight,
                    used.height + verticalInsets
                )
            )
        }
    }

    func sizeThatFits(
        _ proposal: ProposedViewSize,
        nsView: NSScrollView,
        context: Context
    ) -> CGSize? {
        CGSize(width: max(1, proposal.width ?? 760), height: preferredHeight)
    }

    private static func positiveFiniteMaximum(_ values: CGFloat...) -> CGFloat {
        values.lazy.filter { $0.isFinite && $0 > 0 }.max() ?? 1
    }
}

/// TextKit-backed renderer for a completed assistant message's text blocks.
///
/// SwiftUI `.textSelection(.enabled)` gives every `Text` its own selection
/// unit, so cross-line/cross-block selection and drag-starting on whitespace
/// do not work. One `NSTextView` covering the whole message restores the
/// native text-selection behavior: drag-select anywhere, copy across lines,
/// Cmd+A within the message. Code blocks and tables are rendered separately
/// (they have their own copy affordances).
struct MessageTextView: NSViewRepresentable {
    private static let maximumLayoutHeight: CGFloat = 10_000_000

    let blocks: [MessageTextBlock]
    let fontSize: CGFloat

    func makeNSView(context: Context) -> SelectableTextView {
        let view = SelectableTextView()
        view.isEditable = false
        view.isRichText = true
        view.drawsBackground = false
        view.backgroundColor = .clear
        view.textContainerInset = .zero
        view.textContainer?.lineFragmentPadding = 0
        view.textContainer?.widthTracksTextView = false
        view.isHorizontallyResizable = false
        view.isVerticallyResizable = true
        view.allowsUndo = false
        view.setAccessibilityLabel("Message")
        return view
    }

    func updateNSView(_ view: SelectableTextView, context: Context) {
        let attributed = Self.attributedContent(blocks: blocks, fontSize: fontSize)
        if view.attributedString() != attributed {
            view.textStorage?.setAttributedString(attributed)
            view.contentVersion &+= 1
            view.invalidateIntrinsicContentSize()
            view.needsLayout = true
        }
    }

    func sizeThatFits(
        _ proposal: ProposedViewSize,
        nsView: SelectableTextView,
        context: Context
    ) -> CGSize? {
        let width = max(1, min(760, proposal.width ?? 760))
        return CGSize(width: width, height: nsView.height(fittingWidth: width))
    }

    /// Builds one continuous NSAttributedString from the text blocks of a
    /// message. Code blocks and tables are represented by a placeholder line
    /// so the copyable text stays contiguous (their real rendering is handled
    /// by the surrounding SwiftUI components).
    static func attributedContent(
        blocks: [MessageTextBlock],
        fontSize: CGFloat
    ) -> NSAttributedString {
        let result = NSMutableAttributedString()
        for (index, block) in blocks.enumerated() {
            if index > 0 {
                result.append(NSAttributedString(string: "\n\n"))
            }
            switch block {
            case .paragraph(let text):
                result.append(Self.paragraph(text, fontSize: fontSize))
            case .heading(let level, let text):
                let size = fontSize + [7, 4, 2, 0, 0, 0][max(0, min(5, level - 1))]
                result.append(Self.styled(text, fontSize: size, bold: true))
            case .listItem(let text, ordered: let ordered, number: let number):
                let marker = ordered ? "\(number). " : "• "
                result.append(Self.styled(marker, fontSize: fontSize))
                result.append(Self.paragraph(text, fontSize: fontSize))
            case .quote(let text):
                result.append(Self.styled("> ", fontSize: fontSize))
                result.append(Self.paragraph(text, fontSize: fontSize))
            case .separator:
                result.append(NSAttributedString(string: "———"))
            }
        }
        return result
    }

    private static func paragraph(_ text: String, fontSize: CGFloat) -> NSAttributedString {
        let style = NSMutableParagraphStyle()
        style.lineSpacing = fontSize * 0.34
        style.lineBreakMode = .byWordWrapping
        return NSAttributedString(string: text, attributes: [
            .font: NSFont.systemFont(ofSize: fontSize),
            .foregroundColor: NSColor.labelColor,
            .paragraphStyle: style,
        ])
    }

    private static func styled(_ text: String, fontSize: CGFloat, bold: Bool = false) -> NSAttributedString {
        let style = NSMutableParagraphStyle()
        style.lineSpacing = fontSize * 0.34
        style.lineBreakMode = .byWordWrapping
        let font = bold
            ? NSFont.systemFont(ofSize: fontSize, weight: .semibold)
            : NSFont.systemFont(ofSize: fontSize)
        return NSAttributedString(string: text, attributes: [
            .font: font,
            .foregroundColor: NSColor.labelColor,
            .paragraphStyle: style,
        ])
    }
}

extension MessageTextView {
    /// The text blocks a message's copyable prose reduces to. Code/table
    /// content is intentionally excluded (rendered natively by SwiftUI).
    enum MessageTextBlock: Equatable, Sendable {
        case paragraph(String)
        case heading(level: Int, text: String)
        case listItem(String, ordered: Bool, number: Int)
        case quote(String)
        case separator
    }

    final class SelectableTextView: NSTextView {
        private var lastMeasuredWidth: CGFloat = 0
        private var lastMeasuredHeight: CGFloat = 0
        /// Bumped whenever the text storage content is replaced, so the height
        /// cache below can be reused across scroll/layout passes without any
        /// TextKit round trip for unchanged rows.
        var contentVersion: Int = 0
        private var lastMeasuredVersion = -1

        override var intrinsicContentSize: NSSize {
            let width = bounds.width > 0 ? bounds.width : max(1, lastMeasuredWidth)
            return NSSize(width: NSView.noIntrinsicMetric, height: height(fittingWidth: width))
        }

        func height(fittingWidth width: CGFloat) -> CGFloat {
            let usableWidth = max(1, width - textContainerInset.width * 2)
            if contentVersion == lastMeasuredVersion, lastMeasuredWidth == usableWidth {
                return lastMeasuredHeight
            }
            if lastMeasuredWidth != usableWidth {
                lastMeasuredWidth = usableWidth
                textContainer?.containerSize = NSSize(
                    width: usableWidth,
                    height: MessageTextView.maximumLayoutHeight
                )
                layoutManager?.invalidateLayout(
                    forCharacterRange: NSRange(location: 0, length: textStorage?.length ?? 0),
                    actualCharacterRange: nil
                )
            }
            guard let textContainer, let layoutManager else {
                return ceil(font?.boundingRectForFont.height ?? 18)
            }
            layoutManager.ensureLayout(for: textContainer)
            let used = layoutManager.usedRect(for: textContainer)
            let result = max(1, ceil(used.height + textContainerInset.height * 2))
            lastMeasuredHeight = result
            lastMeasuredVersion = contentVersion
            return result
        }
    }
}
