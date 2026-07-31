package dev.jcodeforge.cli;

import org.jline.utils.AttributedString;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Buffers incomplete Markdown syntax and emits complete blocks as model deltas
 * arrive. A final flush also renders an unfinished paragraph or code fence.
 */
final class StreamingMarkdownRenderer {
    private static final Pattern FENCE_OPEN =
            Pattern.compile(" {0,3}(`{3,}|~{3,})(.*)");

    private final TerminalIO terminal;
    private final TerminalMarkdownRenderer renderer;
    private final StringBuilder pending = new StringBuilder();
    private boolean separatorBeforeNextBlock;

    StreamingMarkdownRenderer(TerminalIO terminal) {
        this(terminal, new TerminalMarkdownRenderer());
    }

    StreamingMarkdownRenderer(
            TerminalIO terminal,
            TerminalMarkdownRenderer renderer
    ) {
        this.terminal = Objects.requireNonNull(terminal, "terminal");
        this.renderer = Objects.requireNonNull(renderer, "renderer");
    }

    void append(String delta) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        pending.append(delta);
        int flushOffset = lastSafeFlushOffset(pending);
        if (flushOffset <= 0) {
            return;
        }

        String completeBlocks = pending.substring(0, flushOffset);
        pending.delete(0, flushOffset);
        emit(completeBlocks, true);
    }

    void complete() {
        if (!pending.isEmpty()) {
            emit(pending.toString(), false);
            pending.setLength(0);
        }
        separatorBeforeNextBlock = false;
    }

    private void emit(String markdown, boolean followedByBlankLine) {
        AttributedString rendered = renderer.render(markdown, terminal.width());
        if (rendered.length() == 0) {
            return;
        }
        if (separatorBeforeNextBlock) {
            terminal.print("\n");
        }
        terminal.print(rendered);
        separatorBeforeNextBlock = followedByBlankLine;
    }

    /**
     * Returns the end of the last blank line outside a fenced code block.
     * Rescanning the small pending tail keeps chunk-boundary handling simple
     * and deterministic.
     */
    static int lastSafeFlushOffset(CharSequence markdown) {
        int safeOffset = -1;
        char openFence = 0;
        int openFenceLength = 0;
        int lineStart = 0;

        for (int index = 0; index < markdown.length(); index++) {
            if (markdown.charAt(index) != '\n') {
                continue;
            }
            String line = markdown.subSequence(lineStart, index).toString();
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }

            if (openFence == 0) {
                Matcher opening = FENCE_OPEN.matcher(line);
                if (opening.matches()) {
                    String marker = opening.group(1);
                    openFence = marker.charAt(0);
                    openFenceLength = marker.length();
                } else if (line.isBlank()) {
                    safeOffset = index + 1;
                }
            } else if (isClosingFence(line, openFence, openFenceLength)) {
                openFence = 0;
                openFenceLength = 0;
            }
            lineStart = index + 1;
        }
        return safeOffset;
    }

    private static boolean isClosingFence(String line, char marker, int minimumLength) {
        int index = 0;
        while (index < line.length() && index < 3 && line.charAt(index) == ' ') {
            index++;
        }
        int markerStart = index;
        while (index < line.length() && line.charAt(index) == marker) {
            index++;
        }
        if (index - markerStart < minimumLength) {
            return false;
        }
        while (index < line.length()) {
            if (!Character.isWhitespace(line.charAt(index))) {
                return false;
            }
            index++;
        }
        return true;
    }
}
