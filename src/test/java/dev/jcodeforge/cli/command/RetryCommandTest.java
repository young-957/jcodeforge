package dev.jcodeforge.cli.command;

import dev.jcodeforge.agent.AgentRunResult;
import dev.jcodeforge.agent.SessionControl;
import dev.jcodeforge.cli.TerminalIO;
import dev.jcodeforge.model.StopReason;
import dev.jcodeforge.model.TokenUsage;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetryCommandTest {
    @Test
    void retriesAPendingTurn() {
        AtomicInteger retries = new AtomicInteger();
        SessionControl session = session(true, retries);

        CommandDisposition disposition = new RetryCommand().execute(
                new CommandContext(session, terminal(new StringWriter())),
                ""
        );

        assertEquals(CommandDisposition.CONTINUE, disposition);
        assertEquals(1, retries.get());
    }

    @Test
    void reportsWhenNothingIsPending() {
        AtomicInteger retries = new AtomicInteger();
        StringWriter output = new StringWriter();

        new RetryCommand().execute(
                new CommandContext(session(false, retries), terminal(output)),
                ""
        );

        assertEquals(0, retries.get());
        assertTrue(output.toString().contains("no failed or interrupted turn"));
    }

    private static SessionControl session(boolean pending, AtomicInteger retries) {
        return new SessionControl() {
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
                return 0;
            }

            @Override
            public boolean hasPendingTurn() {
                return pending;
            }

            @Override
            public AgentRunResult retry() {
                retries.incrementAndGet();
                return new AgentRunResult(
                        "",
                        StopReason.END_TURN,
                        1,
                        TokenUsage.EMPTY
                );
            }
        };
    }

    private static TerminalIO terminal(StringWriter output) {
        return new TerminalIO(
                new BufferedReader(new StringReader("")),
                new PrintWriter(output, true)
        );
    }
}
