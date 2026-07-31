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

    private static TerminalAgentEvents events(StringWriter output) {
        TerminalIO terminal = new TerminalIO(
                new BufferedReader(new StringReader("")),
                new PrintWriter(output, true)
        );
        return new TerminalAgentEvents(terminal, false);
    }
}
