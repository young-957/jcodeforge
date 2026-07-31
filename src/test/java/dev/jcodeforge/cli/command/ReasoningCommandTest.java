package dev.jcodeforge.cli.command;

import dev.jcodeforge.agent.SessionControl;
import dev.jcodeforge.cli.TerminalIO;
import dev.jcodeforge.model.ReasoningEffort;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReasoningCommandTest {
    @Test
    void selectsReasoningEffortFromTheMenu() {
        FakeSession session = new FakeSession();
        StringWriter output = new StringWriter();

        new ReasoningCommand().execute(
                new CommandContext(session, terminal("4\n", output)),
                ""
        );

        assertEquals(ReasoningEffort.HIGH, session.reasoningEffort());
        assertTrue(output.toString().contains("Low"));
        assertTrue(output.toString().contains("Reasoning effort changed: auto -> high"));
    }

    @Test
    void acceptsDirectValuesAndRejectsUnknownOnes() {
        FakeSession session = new FakeSession();
        StringWriter output = new StringWriter();
        ReasoningCommand command = new ReasoningCommand();
        CommandContext context = new CommandContext(session, terminal("", output));

        command.execute(context, "medium");
        assertEquals(ReasoningEffort.MEDIUM, session.reasoningEffort());

        command.execute(context, "extreme");
        assertEquals(ReasoningEffort.MEDIUM, session.reasoningEffort());
        assertTrue(output.toString().contains("expected auto, low, medium, or high"));
    }

    private static TerminalIO terminal(String input, StringWriter output) {
        return new TerminalIO(
                new BufferedReader(new StringReader(input)),
                new PrintWriter(output, true)
        );
    }

    private static final class FakeSession implements SessionControl {
        private ReasoningEffort effort = ReasoningEffort.AUTO;

        @Override
        public String model() {
            return "model";
        }

        @Override
        public void switchModel(String model) {
        }

        @Override
        public ReasoningEffort reasoningEffort() {
            return effort;
        }

        @Override
        public void switchReasoningEffort(ReasoningEffort effort) {
            this.effort = effort;
        }

        @Override
        public void clear() {
        }

        @Override
        public int messageCount() {
            return 0;
        }
    }
}
