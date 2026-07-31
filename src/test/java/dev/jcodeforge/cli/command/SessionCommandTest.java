package dev.jcodeforge.cli.command;

import dev.jcodeforge.agent.SessionControl;
import dev.jcodeforge.cli.TerminalIO;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionCommandTest {
    @Test
    void printsPersistentSessionDetails() {
        StringWriter output = new StringWriter();
        SessionCommand command = new SessionCommand(
                "session-123",
                Path.of("/workspace/.jcodeforge/sessions/session-123.jsonl"),
                true
        );

        command.execute(
                new CommandContext(
                        new FakeSession(),
                        new TerminalIO(
                                new BufferedReader(new StringReader("")),
                                new PrintWriter(output, true)
                        )
                ),
                ""
        );

        assertTrue(output.toString().contains("Session ID: session-123"));
        assertTrue(output.toString().contains("Messages: 4"));
        assertTrue(output.toString().contains("Pending turn: no"));
        assertTrue(output.toString().contains("Opened: resumed"));
    }

    private static final class FakeSession implements SessionControl {
        @Override
        public String model() {
            return "model";
        }

        @Override
        public void switchModel(String model) {
        }

        @Override
        public void clear() {
        }

        @Override
        public int messageCount() {
            return 4;
        }
    }
}
