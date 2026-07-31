package dev.jcodeforge.cli;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StreamingMarkdownRendererTest {
    @Test
    void preservesMarkdownSyntaxSplitAcrossModelDeltas() {
        StringWriter output = new StringWriter();
        StreamingMarkdownRenderer renderer = renderer(output);

        renderer.append("这是 **粗");
        renderer.append("体** 和 `代");
        renderer.append("码`");
        assertEquals("", output.toString());

        renderer.complete();

        assertEquals("这是 粗体 和 代码\n", output.toString());
    }

    @Test
    void emitsACompleteBlockBeforeTheWholeResponseFinishes() {
        StringWriter output = new StringWriter();
        StreamingMarkdownRenderer renderer = renderer(output);

        renderer.append("# 标题\n\n");
        assertEquals("▌ 标题\n", output.toString());

        renderer.append("后续段落");
        renderer.complete();

        assertEquals("▌ 标题\n\n后续段落\n", output.toString());
    }

    @Test
    void doesNotFlushOnBlankLinesInsideAFencedCodeBlock() {
        StringWriter output = new StringWriter();
        StreamingMarkdownRenderer renderer = renderer(output);

        renderer.append("```java\nline one\n\n");
        assertEquals("", output.toString());

        renderer.append("line two\n```\n\n");

        String text = output.toString();
        assertTrue(text.contains("┌─ java"));
        assertTrue(text.contains("│ line one"));
        assertTrue(text.contains("│ line two"));
        assertFalse(text.contains("```"));
    }

    @Test
    void recognizesAClosingFenceSplitAcrossChunks() {
        StringWriter output = new StringWriter();
        StreamingMarkdownRenderer renderer = renderer(output);

        renderer.append("~~~text\ncontent\n~~");
        renderer.append("~\n\n");

        assertTrue(output.toString().contains("│ content"));
    }

    @Test
    void findsOnlyBlankLinesOutsideFencesAsSafeBoundaries() {
        assertEquals(
                -1,
                StreamingMarkdownRenderer.lastSafeFlushOffset(
                        "```text\nfirst\n\nsecond\n"
                )
        );
        assertEquals(
                27,
                StreamingMarkdownRenderer.lastSafeFlushOffset(
                        "```text\nfirst\n\nsecond\n```\n\ntrailing"
                )
        );
    }

    private static StreamingMarkdownRenderer renderer(StringWriter output) {
        TerminalIO terminal = new TerminalIO(
                new BufferedReader(new StringReader("")),
                new PrintWriter(output, true)
        );
        return new StreamingMarkdownRenderer(terminal);
    }
}
