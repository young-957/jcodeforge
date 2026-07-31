package dev.jcodeforge.cli;

import org.commonmark.Extension;
import org.commonmark.ext.gfm.strikethrough.Strikethrough;
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableBody;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TableHead;
import org.commonmark.ext.gfm.tables.TableRow;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.LinkReferenceDefinition;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.Parser;
import org.jline.utils.AttributedString;
import org.jline.utils.AttributedStringBuilder;
import org.jline.utils.AttributedStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Converts model-authored Markdown into terminal-native styled text.
 *
 * <p>The renderer deliberately does not produce HTML. Styles are represented
 * by JLine attributed strings so capable terminals receive ANSI sequences,
 * while redirected output receives the same content without control codes.</p>
 */
final class TerminalMarkdownRenderer {
    private static final AttributedStyle DEFAULT = AttributedStyle.DEFAULT;
    private static final AttributedStyle ACCENT =
            AttributedStyle.DEFAULT.foreground(AttributedStyle.CYAN + AttributedStyle.BRIGHT);
    private static final AttributedStyle HEADING = ACCENT.bold();
    private static final AttributedStyle MUTED =
            AttributedStyle.DEFAULT.foreground(AttributedStyle.CYAN).faint();
    private static final AttributedStyle CODE =
            AttributedStyle.DEFAULT.foreground(AttributedStyle.CYAN);
    private static final AttributedStyle LINK =
            AttributedStyle.DEFAULT.foreground(AttributedStyle.BLUE + AttributedStyle.BRIGHT)
                    .underline();

    private final Parser parser;

    TerminalMarkdownRenderer() {
        List<Extension> extensions = List.of(
                TablesExtension.create(),
                StrikethroughExtension.create()
        );
        this.parser = Parser.builder()
                .extensions(extensions)
                .build();
    }

    AttributedString render(String markdown, int terminalWidth) {
        Objects.requireNonNull(markdown, "markdown");
        Node document = parser.parse(markdown);
        AttributedString rendered = renderBlocks(document, Math.max(20, terminalWidth), false);
        if (rendered.length() == 0) {
            return AttributedString.EMPTY;
        }

        AttributedStringBuilder output = new AttributedStringBuilder(rendered.length() + 1);
        output.append(rendered);
        if (rendered.charAt(rendered.length() - 1) != '\n') {
            output.append('\n');
        }
        return output.toAttributedString();
    }

    private AttributedString renderBlocks(Node parent, int width, boolean compact) {
        AttributedStringBuilder output = new AttributedStringBuilder();
        boolean wroteBlock = false;
        for (Node child = parent.getFirstChild(); child != null; child = child.getNext()) {
            AttributedString block = trimTrailingNewlines(renderBlock(child, width));
            if (block.length() == 0) {
                continue;
            }
            if (wroteBlock) {
                output.append(compact ? "\n" : "\n\n");
            }
            output.append(block);
            wroteBlock = true;
        }
        return output.toAttributedString();
    }

    private AttributedString renderBlock(Node node, int width) {
        if (node instanceof Paragraph || node instanceof Heading) {
            return renderTextBlock(node);
        }
        if (node instanceof FencedCodeBlock codeBlock) {
            return renderCodeBlock(codeBlock.getLiteral(), codeBlock.getInfo());
        }
        if (node instanceof IndentedCodeBlock codeBlock) {
            return renderCodeBlock(codeBlock.getLiteral(), "");
        }
        if (node instanceof BulletList list) {
            return renderList(list, false, 1, width);
        }
        if (node instanceof OrderedList list) {
            return renderList(list, true, list.getStartNumber(), width);
        }
        if (node instanceof BlockQuote) {
            AttributedString content = renderBlocks(node, Math.max(20, width - 2), false);
            return prefixLines(content, "│ ", "│ ", MUTED);
        }
        if (node instanceof TableBlock table) {
            return renderTable(table, width);
        }
        if (node instanceof ThematicBreak) {
            return new AttributedString("────────────────────────────────────────", MUTED);
        }
        if (node instanceof HtmlBlock html) {
            return new AttributedString(sanitize(html.getLiteral()), MUTED);
        }
        if (node instanceof LinkReferenceDefinition) {
            return AttributedString.EMPTY;
        }
        if (node.getFirstChild() != null) {
            return renderBlocks(node, width, false);
        }
        return AttributedString.EMPTY;
    }

    private AttributedString renderTextBlock(Node node) {
        AttributedStringBuilder output = new AttributedStringBuilder();
        if (node instanceof Heading) {
            output.append("▌ ", ACCENT);
            renderInlineChildren(node, output, HEADING);
        } else {
            renderInlineChildren(node, output, DEFAULT);
        }
        return output.toAttributedString();
    }

    private AttributedString renderCodeBlock(String literal, String info) {
        AttributedStringBuilder output = new AttributedStringBuilder();
        String language = firstWord(sanitize(info));
        if (!language.isEmpty()) {
            output.append("┌─ ", MUTED);
            output.append(language, ACCENT);
            output.append('\n');
        }

        String normalized = sanitize(literal);
        String[] lines = normalized.split("\n", -1);
        int lineCount = lines.length;
        if (lineCount > 0 && lines[lineCount - 1].isEmpty()) {
            lineCount--;
        }
        if (lineCount == 0) {
            output.append("│ ", MUTED);
        } else {
            for (int i = 0; i < lineCount; i++) {
                if (i > 0) {
                    output.append('\n');
                }
                output.append("│ ", MUTED);
                output.append(lines[i], CODE);
            }
        }
        if (!language.isEmpty()) {
            output.append('\n');
            output.append("└─", MUTED);
        }
        return output.toAttributedString();
    }

    private AttributedString renderList(Node list, boolean ordered, int start, int width) {
        AttributedStringBuilder output = new AttributedStringBuilder();
        int number = start;
        boolean first = true;
        for (Node child = list.getFirstChild(); child != null; child = child.getNext()) {
            if (!(child instanceof ListItem)) {
                continue;
            }
            if (!first) {
                output.append('\n');
            }
            String marker = ordered ? number++ + ". " : "• ";
            AttributedString content = renderBlocks(
                    child,
                    Math.max(20, width - marker.length()),
                    true
            );
            output.append(prefixLines(content, marker, " ".repeat(marker.length()), ACCENT));
            first = false;
        }
        return output.toAttributedString();
    }

    private AttributedString renderTable(TableBlock table, int terminalWidth) {
        List<TableRowData> rows = collectTableRows(table);
        if (rows.isEmpty()) {
            return AttributedString.EMPTY;
        }

        int columnCount = rows.stream()
                .mapToInt(row -> row.cells().size())
                .max()
                .orElse(0);
        if (columnCount == 0) {
            return AttributedString.EMPTY;
        }

        int[] widths = tableWidths(rows, columnCount, terminalWidth);
        AttributedStringBuilder output = new AttributedStringBuilder();
        appendBorder(output, "┌", "┬", "┐", widths);
        output.append('\n');
        for (int rowIndex = 0; rowIndex < rows.size(); rowIndex++) {
            TableRowData row = rows.get(rowIndex);
            appendTableRow(output, row, widths);
            if (rowIndex < rows.size() - 1) {
                output.append('\n');
                if (row.header() && !rows.get(rowIndex + 1).header()) {
                    appendBorder(output, "├", "┼", "┤", widths);
                    output.append('\n');
                }
            }
        }
        output.append('\n');
        appendBorder(output, "└", "┴", "┘", widths);
        return output.toAttributedString();
    }

    private List<TableRowData> collectTableRows(TableBlock table) {
        List<TableRowData> rows = new ArrayList<>();
        for (Node section = table.getFirstChild(); section != null; section = section.getNext()) {
            boolean header = section instanceof TableHead;
            if (!(header || section instanceof TableBody)) {
                continue;
            }
            for (Node rowNode = section.getFirstChild();
                 rowNode != null;
                 rowNode = rowNode.getNext()) {
                if (!(rowNode instanceof TableRow)) {
                    continue;
                }
                List<TableCellData> cells = new ArrayList<>();
                for (Node cellNode = rowNode.getFirstChild();
                     cellNode != null;
                     cellNode = cellNode.getNext()) {
                    if (!(cellNode instanceof TableCell cell)) {
                        continue;
                    }
                    AttributedStyle base = header || cell.isHeader()
                            ? AttributedStyle.DEFAULT.bold()
                            : DEFAULT;
                    AttributedStringBuilder value = new AttributedStringBuilder();
                    renderInlineChildren(cell, value, base);
                    cells.add(new TableCellData(
                            collapseCellWhitespace(value.toAttributedString()),
                            cell.getAlignment()
                    ));
                }
                rows.add(new TableRowData(cells, header));
            }
        }
        return rows;
    }

    private int[] tableWidths(
            List<TableRowData> rows,
            int columnCount,
            int terminalWidth
    ) {
        int[] widths = new int[columnCount];
        for (TableRowData row : rows) {
            for (int column = 0; column < row.cells().size(); column++) {
                widths[column] = Math.max(
                        widths[column],
                        row.cells().get(column).value().columnLength()
                );
            }
        }
        int maximumCellWidth = Math.max(3, terminalWidth - 4);
        for (int column = 0; column < widths.length; column++) {
            widths[column] = Math.max(1, Math.min(widths[column], maximumCellWidth));
        }

        int availableContentWidth = Math.max(
                columnCount,
                terminalWidth - (columnCount * 3) - 1
        );
        while (sum(widths) > availableContentWidth) {
            int widest = widestShrinkableColumn(widths);
            if (widest < 0) {
                break;
            }
            widths[widest]--;
        }
        return widths;
    }

    private void appendTableRow(
            AttributedStringBuilder output,
            TableRowData row,
            int[] widths
    ) {
        output.append("│", MUTED);
        for (int column = 0; column < widths.length; column++) {
            TableCellData cell = column < row.cells().size()
                    ? row.cells().get(column)
                    : new TableCellData(AttributedString.EMPTY, null);
            output.append(' ');
            output.append(alignCell(cell.value(), widths[column], cell.alignment()));
            output.append(' ');
            output.append("│", MUTED);
        }
    }

    private void appendBorder(
            AttributedStringBuilder output,
            String left,
            String separator,
            String right,
            int[] widths
    ) {
        output.append(left, MUTED);
        for (int column = 0; column < widths.length; column++) {
            output.append("─".repeat(widths[column] + 2), MUTED);
            output.append(column == widths.length - 1 ? right : separator, MUTED);
        }
    }

    private AttributedString alignCell(
            AttributedString value,
            int width,
            TableCell.Alignment alignment
    ) {
        AttributedString visible = truncate(value, width);
        int padding = Math.max(0, width - visible.columnLength());
        int leftPadding = switch (alignment == null ? TableCell.Alignment.LEFT : alignment) {
            case RIGHT -> padding;
            case CENTER -> padding / 2;
            case LEFT -> 0;
        };
        int rightPadding = padding - leftPadding;

        AttributedStringBuilder output = new AttributedStringBuilder();
        output.append(" ".repeat(leftPadding));
        output.append(visible);
        output.append(" ".repeat(rightPadding));
        return output.toAttributedString();
    }

    private AttributedString truncate(AttributedString value, int width) {
        if (value.columnLength() <= width) {
            return value;
        }
        if (width <= 1) {
            return new AttributedString("…", MUTED);
        }
        AttributedString prefix = value.columnSubSequence(0, width - 1);
        AttributedStringBuilder output = new AttributedStringBuilder();
        output.append(prefix);
        output.append("…", MUTED);
        return output.toAttributedString();
    }

    private void renderInlineChildren(
            Node parent,
            AttributedStringBuilder output,
            AttributedStyle style
    ) {
        for (Node child = parent.getFirstChild(); child != null; child = child.getNext()) {
            renderInline(child, output, style);
        }
    }

    private void renderInline(
            Node node,
            AttributedStringBuilder output,
            AttributedStyle style
    ) {
        if (node instanceof Text text) {
            output.append(sanitize(text.getLiteral()), style);
            return;
        }
        if (node instanceof SoftLineBreak || node instanceof HardLineBreak) {
            output.append('\n');
            return;
        }
        if (node instanceof StrongEmphasis) {
            renderInlineChildren(node, output, new AttributedStyle(style).bold());
            return;
        }
        if (node instanceof Emphasis) {
            renderInlineChildren(node, output, new AttributedStyle(style).italic());
            return;
        }
        if (node instanceof Strikethrough) {
            renderInlineChildren(node, output, new AttributedStyle(style).crossedOut());
            return;
        }
        if (node instanceof Code code) {
            output.append(sanitize(code.getLiteral()), overlay(style, CODE));
            return;
        }
        if (node instanceof Link link) {
            renderInlineChildren(node, output, overlay(style, LINK));
            String destination = sanitize(link.getDestination()).trim();
            if (!destination.isEmpty()) {
                output.append(" (", new AttributedStyle(style).faint());
                output.append(destination, overlay(style, LINK));
                output.append(")", new AttributedStyle(style).faint());
            }
            return;
        }
        if (node instanceof Image image) {
            output.append("[image: ", new AttributedStyle(style).faint());
            output.append(sanitize(plainInlineText(image)), style);
            output.append("]", new AttributedStyle(style).faint());
            String destination = sanitize(image.getDestination()).trim();
            if (!destination.isEmpty()) {
                output.append(" (", new AttributedStyle(style).faint());
                output.append(destination, overlay(style, LINK));
                output.append(")", new AttributedStyle(style).faint());
            }
            return;
        }
        if (node instanceof HtmlInline html) {
            output.append(sanitize(html.getLiteral()), new AttributedStyle(style).faint());
            return;
        }
        if (node.getFirstChild() != null) {
            renderInlineChildren(node, output, style);
        }
    }

    private static AttributedStyle overlay(
            AttributedStyle base,
            AttributedStyle decoration
    ) {
        AttributedStyle result = new AttributedStyle(base);
        long mask = decoration.getMask();
        long style = decoration.getStyle();
        return new AttributedStyle(
                (result.getStyle() & ~mask) | (style & mask),
                result.getMask() | mask
        );
    }

    private static AttributedString prefixLines(
            AttributedString content,
            String firstPrefix,
            String continuationPrefix,
            AttributedStyle prefixStyle
    ) {
        if (content.length() == 0) {
            return AttributedString.EMPTY;
        }
        AttributedStringBuilder output = new AttributedStringBuilder();
        int lineStart = 0;
        boolean first = true;
        while (lineStart <= content.length()) {
            int newline = indexOf(content, '\n', lineStart);
            int lineEnd = newline >= 0 ? newline : content.length();
            output.append(first ? firstPrefix : continuationPrefix, prefixStyle);
            output.append(content.subSequence(lineStart, lineEnd));
            if (newline < 0) {
                break;
            }
            output.append('\n');
            lineStart = newline + 1;
            first = false;
        }
        return output.toAttributedString();
    }

    private static AttributedString collapseCellWhitespace(AttributedString value) {
        AttributedStringBuilder output = new AttributedStringBuilder();
        boolean pendingSpace = false;
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            if (Character.isWhitespace(character)) {
                pendingSpace = output.length() > 0;
                continue;
            }
            if (pendingSpace) {
                output.append(' ');
                pendingSpace = false;
            }
            output.append(
                    value.subSequence(index, index + 1)
            );
        }
        return output.toAttributedString();
    }

    private static String plainInlineText(Node parent) {
        StringBuilder output = new StringBuilder();
        for (Node child = parent.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Text text) {
                output.append(text.getLiteral());
            } else if (child instanceof Code code) {
                output.append(code.getLiteral());
            } else if (child instanceof SoftLineBreak || child instanceof HardLineBreak) {
                output.append(' ');
            } else if (child.getFirstChild() != null) {
                output.append(plainInlineText(child));
            }
        }
        return output.toString();
    }

    private static AttributedString trimTrailingNewlines(AttributedString value) {
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '\n') {
            end--;
        }
        return end == value.length() ? value : value.subSequence(0, end);
    }

    private static int indexOf(AttributedString value, char character, int fromIndex) {
        for (int index = fromIndex; index < value.length(); index++) {
            if (value.charAt(index) == character) {
                return index;
            }
        }
        return -1;
    }

    private static int sum(int[] values) {
        int total = 0;
        for (int value : values) {
            total += value;
        }
        return total;
    }

    private static int widestShrinkableColumn(int[] widths) {
        int widest = -1;
        for (int column = 0; column < widths.length; column++) {
            if (widths[column] > 1
                    && (widest < 0 || widths[column] > widths[widest])) {
                widest = column;
            }
        }
        return widest;
    }

    private static String firstWord(String value) {
        String trimmed = value.trim();
        int space = trimmed.indexOf(' ');
        return space >= 0 ? trimmed.substring(0, space) : trimmed;
    }

    static String sanitize(String value) {
        StringBuilder safe = new StringBuilder(value.length());
        for (int offset = 0; offset < value.length(); ) {
            int codePoint = value.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (codePoint == '\n') {
                safe.append('\n');
            } else if (codePoint == '\t') {
                safe.append("    ");
            } else if (!Character.isISOControl(codePoint)) {
                safe.appendCodePoint(codePoint);
            }
        }
        return safe.toString();
    }

    private record TableRowData(List<TableCellData> cells, boolean header) {
    }

    private record TableCellData(
            AttributedString value,
            TableCell.Alignment alignment
    ) {
    }
}
