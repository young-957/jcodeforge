package dev.jcodeforge.cli;

import dev.jcodeforge.model.ModelRetry;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerminalAgentEventsTest {
    @Test
    void rendersDeltasContinuouslyAndAddsOnlyTheRequiredFinalNewline() {
        StringWriter output = new StringWriter();
        TerminalAgentEvents events = events(output);

        events.onAssistantTextDelta("你");
        events.onAssistantTextDelta("好");
        events.onAssistantTextComplete();
        events.onAssistantTextDelta("done\n");
        events.onAssistantTextComplete();

        assertEquals("你好\ndone\n", output.toString());
    }

    @Test
    void reportsRetryProgress() {
        StringWriter output = new StringWriter();
        TerminalAgentEvents events = events(output);

        events.onModelRetry(new ModelRetry(
                1,
                2,
                Duration.ofMillis(500),
                "temporary EOF"
        ));

        assertTrue(output.toString().contains("[retry] temporary EOF"));
        assertTrue(output.toString().contains("1/2"));
        assertTrue(output.toString().contains("500 ms"));
    }

    @Test
    void rendersMarkdownInsteadOfPrintingItsSourceMarkers() {
        StringWriter output = new StringWriter();
        TerminalAgentEvents events = events(output);

        events.onAssistantTextDelta("""
                ## 结果

                | 功能 | 状态 |
                | --- | --- |
                | Markdown | 已支持 |
                """);
        events.onAssistantTextComplete();

        String text = output.toString();
        assertTrue(text.contains("▌ 结果"));
        assertTrue(text.contains("┌"));
        assertTrue(text.contains("Markdown"));
        assertFalse(text.contains("##"));
        assertFalse(text.contains("| --- |"));
    }

    @Test
    void hidesThinkingByDefaultAndCanShowItSeparatelyFromTheAnswer() {
        StringWriter hiddenOutput = new StringWriter();
        TerminalAgentEvents hidden = events(hiddenOutput);
        hidden.onAssistantThinkingDelta("private summary");
        hidden.onAssistantTextDelta("answer");
        hidden.onAssistantTextComplete();
        assertEquals("answer\n", hiddenOutput.toString());

        StringWriter visibleOutput = new StringWriter();
        TerminalAgentEvents visible = new TerminalAgentEvents(
                terminal(visibleOutput),
                false,
                true
        );
        visible.onAssistantThinkingDelta("先检查项目。");
        visible.onAssistantTextDelta("最终答案");
        visible.onAssistantTextComplete();

        String rendered = visibleOutput.toString();
        assertTrue(rendered.contains("[thinking]"));
        assertTrue(rendered.contains("先检查项目。"));
        assertTrue(rendered.contains("最终答案"));
        assertTrue(rendered.indexOf("先检查项目。") < rendered.indexOf("最终答案"));
    }

    private static TerminalAgentEvents events(StringWriter output) {
        return new TerminalAgentEvents(terminal(output), false);
    }

    private static TerminalIO terminal(StringWriter output) {
        TerminalIO terminal = new TerminalIO(
                new BufferedReader(new StringReader("")),
                new PrintWriter(output, true)
        );
        return terminal;
    }
}
