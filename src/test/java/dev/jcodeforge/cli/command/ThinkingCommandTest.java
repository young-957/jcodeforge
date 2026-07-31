package dev.jcodeforge.cli.command;

import dev.jcodeforge.agent.SessionControl;
import dev.jcodeforge.cli.TerminalIO;
import dev.jcodeforge.cli.ThinkingDisplayControl;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringReader;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThinkingCommandTest {
    @Test
    void selectsThinkingVisibilityAndAcceptsDirectValues() {
        MutableThinkingDisplay display = new MutableThinkingDisplay();
        StringWriter output = new StringWriter();
        CommandContext context = new CommandContext(
                new FakeSession(),
                terminal("1\n", output),
                dev.jcodeforge.model.ModelCatalog.empty(),
                display
        );
        ThinkingCommand command = new ThinkingCommand();

        command.execute(context, "");
        assertTrue(display.thinkingVisible());
        assertTrue(output.toString().contains("Thinking summaries will be shown"));

        command.execute(context, "off");
        assertFalse(display.thinkingVisible());
    }

    @Test
    void rejectsUnknownVisibilityWithoutChangingIt() {
        MutableThinkingDisplay display = new MutableThinkingDisplay();
        display.setThinkingVisible(true);
        StringWriter output = new StringWriter();
        CommandContext context = new CommandContext(
                new FakeSession(),
                terminal("", output),
                dev.jcodeforge.model.ModelCatalog.empty(),
                display
        );

        new ThinkingCommand().execute(context, "maybe");

        assertTrue(display.thinkingVisible());
        assertTrue(output.toString().contains("Use /thinking on or /thinking off"));
    }

    private static TerminalIO terminal(String input, StringWriter output) {
        return new TerminalIO(
                new BufferedReader(new StringReader(input)),
                new PrintWriter(output, true)
        );
    }

    private static final class MutableThinkingDisplay implements ThinkingDisplayControl {
        private boolean visible;

        @Override
        public boolean thinkingVisible() {
            return visible;
        }

        @Override
        public void setThinkingVisible(boolean visible) {
            this.visible = visible;
        }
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
            return 0;
        }
    }
}
