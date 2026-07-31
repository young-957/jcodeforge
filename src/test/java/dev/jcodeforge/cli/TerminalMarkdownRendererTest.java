package dev.jcodeforge.cli;

import org.jline.utils.AttributedString;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalMarkdownRendererTest {
    private final TerminalMarkdownRenderer renderer = new TerminalMarkdownRenderer();

    @Test
    void rendersCommonMarkdownAsReadableTerminalText() {
        AttributedString rendered = renderer.render("""
                # 项目概览

                这是 **粗体**、*斜体*、`inlineCode` 和 [文档](https://example.com)。

                > 注意事项

                - 第一项
                - 第二项

                1. 分析
                2. 实现

                ~~已废弃~~
                """, 100);

        String text = rendered.toString();
        assertTrue(text.contains("▌ 项目概览"));
        assertTrue(text.contains("粗体"));
        assertTrue(text.contains("inlineCode"));
        assertTrue(text.contains("文档 (https://example.com)"));
        assertTrue(text.contains("│ 注意事项"));
        assertTrue(text.contains("• 第一项"));
        assertTrue(text.contains("1. 分析"));
        assertTrue(text.contains("已废弃"));
        assertFalse(text.contains("**"));
        assertFalse(text.contains("`inlineCode`"));
        assertFalse(text.contains("~~"));
    }

    @Test
    void rendersGfmTablesWithCjkAwareBorders() {
        AttributedString rendered = renderer.render("""
                | 功能 | 状态 |
                | :--- | ---: |
                | 流式输出 | 已完成 |
                | 模型切换 | 已完成 |
                """, 80);

        String text = rendered.toString();
        assertTrue(text.contains("┌"));
        assertTrue(text.contains("┬"));
        assertTrue(text.contains("├"));
        assertTrue(text.contains("┼"));
        assertTrue(text.contains("└"));
        assertTrue(text.contains("│ 功能"));
        assertTrue(text.contains("流式输出"));
        assertTrue(text.contains("已完成"));
        assertFalse(text.contains(":---"));
        assertFalse(text.contains("---:"));
    }

    @Test
    void rendersFencedCodeWithoutFenceMarkers() {
        AttributedString rendered = renderer.render("""
                ```java
                System.out.println("hello");
                ```
                """, 100);

        String text = rendered.toString();
        assertTrue(text.contains("┌─ java"));
        assertTrue(text.contains("│ System.out.println(\"hello\");"));
        assertTrue(text.contains("└─"));
        assertFalse(text.contains("```"));
    }

    @Test
    void stripsTerminalControlCharactersFromModelTextAndLinks() {
        AttributedString rendered = renderer.render(
                "safe\u001B[31m red [link](https://example.com/\u0007bell)",
                100
        );

        String text = rendered.toString();
        assertFalse(text.contains("\u001B"));
        assertFalse(text.contains("\u0007"));
        assertTrue(text.contains("safe[31m red"));
        assertTrue(text.contains("https://example.com/bell"));
    }

    @Test
    void truncatesWideTablesToTheTerminalWidth() {
        AttributedString rendered = renderer.render("""
                | 中文字段一 | 中文字段二 | 中文字段三 |
                | --- | --- | --- |
                | 一段非常长的中文内容 | 另一段非常长的中文内容 | 最后一段非常长的内容 |
                """, 40);

        for (String line : rendered.toString().split("\n")) {
            assertTrue(
                    new AttributedString(line).columnLength() <= 40,
                    () -> "line exceeds terminal width: " + line
            );
        }
    }
}
